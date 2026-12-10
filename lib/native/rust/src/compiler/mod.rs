pub mod normalize;
pub mod patch;
pub mod result;
pub mod schema;

use serde_json::{Map as JsonMap, Value as JsonValue};
use sha2::{Digest, Sha256};
use std::fs;
use std::path::Path;
use std::sync::Mutex;

use crate::engine;
use crate::io::{load_overrides, write_atomic};
use crate::model::{CompileRawResult, CompileRequest, CompileResult, REQUEST_SCHEMA_VERSION};

struct CompiledRoot {
    root: JsonValue,
    warnings: Vec<String>,
}

// Boa 在构建和收集 JS realm 时使用内部可变性。start/reload、配置预览和分组
// 检查都可能并发请求编译；将整个事务串行化，使不同的 JNI/ABI 调用方绝不会
// 同时进入引擎。
static COMPILER_LOCK: Mutex<()> = Mutex::new(());

fn with_compile_lock<T>(compile: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    // 被捕获的 panic 会使 std::sync::Mutex 中毒。失败的上下文在展开（unwinding）
    // 期间已被丢弃，因此后续编译可以安全获取锁并报告各自的结果。
    let _guard = COMPILER_LOCK
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    compile()
}

pub fn compile_request(
    request: CompileRequest,
    write_output: bool,
) -> Result<CompileResult, String> {
    with_compile_lock(|| compile_request_unlocked(request, write_output))
}

fn compile_request_unlocked(
    request: CompileRequest,
    write_output: bool,
) -> Result<CompileResult, String> {
    if request.schema_version != REQUEST_SCHEMA_VERSION {
        return Err(format!(
            "unsupported schema version: {}",
            request.schema_version
        ));
    }
    // 透传（passthrough）仅存在于内存中：解密后的源字节即结果，逐字节一致。
    if request.passthrough {
        if write_output {
            return Err("passthrough output is only available in memory".to_string());
        }
        let (final_yaml, _) = load_source_yaml(&request)?;
        return Ok(CompileResult {
            success: true,
            fingerprint: fingerprint_for(request.profile_uuid.as_bytes(), final_yaml.as_bytes()),
            final_yaml,
            warnings: Vec::new(),
            error: None,
        });
    }
    if request_source_is_age_encrypted(&request)? {
        return Err(
            "encrypted profiles must use native compile raw output; YAML output is disabled"
                .to_string(),
        );
    }

    let compiled = compile_root(&request)?;

    let final_yaml =
        normalize::encode_root(compiled.root).map_err(|err| format!("encode final yaml: {err}"))?;
    let fingerprint = fingerprint_for(request.profile_uuid.as_bytes(), final_yaml.as_bytes());

    if write_output {
        let output_path = request.output_path.trim();
        if output_path.is_empty() {
            return Err("compile mode requires outputPath".to_string());
        }
        write_atomic(Path::new(&output_path), final_yaml.as_bytes())
            .map_err(|err| format!("write runtime yaml: {err}"))?;
    }

    Ok(CompileResult {
        success: true,
        fingerprint,
        final_yaml,
        warnings: compiled.warnings,
        error: None,
    })
}

/// 预览/检查查询与原始转换器走同一条根编译路径，但在透传模式下仍保持可用：
/// 即使 `compile_raw_request` 拒绝把透传当作 JSON 转换，分组预览也必须读取
/// （可能已解密的）源文档。
pub(crate) fn compile_root_config_raw(request: CompileRequest) -> Result<String, String> {
    let compiled = compile_root(&request)?;
    serde_json::to_string(&compiled.root).map_err(|err| format!("encode raw config json: {err}"))
}

pub fn compile_raw_request(request: CompileRequest) -> Result<CompileRawResult, String> {
    with_compile_lock(|| compile_raw_request_unlocked(request))
}

fn compile_raw_request_unlocked(request: CompileRequest) -> Result<CompileRawResult, String> {
    if request.passthrough {
        return Err("passthrough is not a JSON conversion".to_string());
    }
    let compiled = compile_root(&request)?;
    let config_raw = serde_json::to_string(&compiled.root)
        .map_err(|err| format!("encode raw config json: {err}"))?;
    let fingerprint = fingerprint_for(request.profile_uuid.as_bytes(), config_raw.as_bytes());
    Ok(CompileRawResult {
        success: true,
        fingerprint,
        config_raw,
        warnings: compiled.warnings,
        error: None,
    })
}

fn compile_root(request: &CompileRequest) -> Result<CompiledRoot, String> {
    if request.schema_version != REQUEST_SCHEMA_VERSION {
        return Err(format!(
            "unsupported schema version: {}",
            request.schema_version
        ));
    }

    let (source_yaml, encrypted) = load_source_yaml(request)?;
    let mut root: JsonValue = engine::yaml::yaml_to_json(&source_yaml)
        .map_err(|err| format!("parse source yaml: {err}"))?;
    drop(source_yaml);

    let loaded_overrides = load_overrides(&request.overrides, encrypted)?;
    let mut warnings = loaded_overrides.warnings;
    let apply_result = engine::apply_overrides(root, &loaded_overrides.items, encrypted)?;
    root = apply_result.root;
    warnings.extend(apply_result.warnings);

    if !root.is_object() {
        return Err("compiled root config must be an object".to_string());
    }
    let object = root
        .as_object()
        .ok_or_else(|| "compiled root config must be an object".to_string())?;
    validate_root_config(object)?;

    Ok(CompiledRoot { root, warnings })
}

fn load_source_yaml(request: &CompileRequest) -> Result<(String, bool), String> {
    let source_bytes =
        fs::read(&request.profile_path).map_err(|err| format!("read profile yaml: {err}"))?;
    let encrypted = is_age_encrypted(&source_bytes);
    let plaintext = if encrypted {
        decrypt_age_source(&source_bytes, request.age_secret_key.as_deref())?
    } else {
        source_bytes
    };
    let source_yaml =
        String::from_utf8(plaintext).map_err(|err| format!("source yaml is not utf-8: {err}"))?;
    Ok((source_yaml, encrypted))
}

fn request_source_is_age_encrypted(request: &CompileRequest) -> Result<bool, String> {
    let source_bytes =
        fs::read(&request.profile_path).map_err(|err| format!("read profile yaml: {err}"))?;
    Ok(is_age_encrypted(&source_bytes))
}

fn is_age_encrypted(bytes: &[u8]) -> bool {
    bytes.starts_with(b"age-encryption.org/v1")
        || bytes.starts_with(b"-----BEGIN AGE ENCRYPTED FILE-----")
}

fn decrypt_age_source(ciphertext: &[u8], secret_key: Option<&str>) -> Result<Vec<u8>, String> {
    let secret_key = secret_key
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .ok_or_else(|| "age encrypted profile requires ageSecretKey".to_string())?;
    let identities = parse_age_identities(secret_key)?;
    let mut last_error = String::new();
    for identity in identities {
        match age::decrypt(&identity, ciphertext) {
            Ok(plaintext) => return Ok(plaintext),
            Err(err) => last_error = err.to_string(),
        }
    }
    if last_error.is_empty() {
        last_error = "no matching age identity".to_string();
    }
    Err(format!("decrypt age profile: {last_error}"))
}

fn parse_age_identities(secret_keys: &str) -> Result<Vec<age::x25519::Identity>, String> {
    let mut identities = Vec::new();
    for (index, raw_line) in secret_keys.lines().enumerate() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if line.starts_with("AGE-SECRET-KEY-PQ-1") {
            return Err(
                "hybrid age secret keys are not supported by the Rust override decryptor yet"
                    .to_string(),
            );
        }
        let identity = line
            .parse::<age::x25519::Identity>()
            .map_err(|err| format!("parse age secret key at line {}: {err}", index + 1))?;
        identities.push(identity);
    }
    if identities.is_empty() {
        return Err("no supported age secret keys found".to_string());
    }
    Ok(identities)
}

fn fingerprint_for(profile_uuid: &[u8], payload: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(profile_uuid);
    hasher.update(payload);
    hex_lower(&hasher.finalize())
}

const HEX_DIGITS: &[u8; 16] = b"0123456789abcdef";

/// 小写十六进制，避免逐字节 `format!` 分配。
pub(crate) fn hex_lower(bytes: &[u8]) -> String {
    let mut encoded = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        encoded.push(HEX_DIGITS[usize::from(byte >> 4)] as char);
        encoded.push(HEX_DIGITS[usize::from(byte & 0x0f)] as char);
    }
    encoded
}

fn validate_root_config(object: &JsonMap<String, JsonValue>) -> Result<(), String> {
    validate_geosite_matcher(object)?;
    Ok(())
}

fn validate_geosite_matcher(object: &JsonMap<String, JsonValue>) -> Result<(), String> {
    let Some(value) = object.get("geosite-matcher") else {
        return Ok(());
    };
    let Some(value) = value.as_str() else {
        return Err(
            "geosite-matcher must be a string (supported values: mph, succinct)".to_string(),
        );
    };
    if matches!(value, "mph" | "succinct") {
        return Ok(());
    }
    Err(format!(
        "geosite-matcher must be one of: mph, succinct (got {value})"
    ))
}

// 供 C++ bridge 跨库调用的 C ABI 导出
use std::ffi::{c_char, CStr, CString};
#[cfg(any(target_os = "linux", target_os = "android"))]
use std::os::raw::c_int;

use crate::compiler::result::{compile_raw_error_json};

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct CompileRawSummary {
    success: bool,
    fingerprint: String,
    warnings: Vec<String>,
    error: Option<String>,
    tun_include_package: Vec<String>,
    tun_exclude_package: Vec<String>,
}

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct NativeInspectResult {
    success: bool,
    payload: String,
    error: Option<String>,
}

/// 直接从编译后文档中取出的分组名，用于没有 mihomo inspect 入口点的内核。
#[cfg(any(target_os = "linux", target_os = "android"))]
fn inspect_group_names_from_raw(config_raw_json: &str, exclude_not_selectable: bool) -> Option<String> {
    let document: serde_json::Value = serde_json::from_str(config_raw_json).ok()?;
    let groups = document.get("proxy-groups")?.as_array()?;
    let names: Vec<&str> = groups
        .iter()
        .filter_map(|group| {
            let object = group.as_object()?;
            let name = object.get("name")?.as_str()?;
            let kind = object.get("type").and_then(|value| value.as_str()).unwrap_or("");
            if exclude_not_selectable && kind != "select" {
                return None;
            }
            Some(name)
        })
        .collect();
    serde_json::to_string(&names).ok()
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub(crate) fn inspect_compiled_group_names_from_raw(
    config_raw_json: &str,
    exclude_not_selectable: bool,
) -> Option<String> {
    inspect_group_names_from_raw(config_raw_json, exclude_not_selectable)
}

/// 将标量引用为 YAML 双引号字符串。
#[cfg(any(target_os = "linux", target_os = "android"))]
fn yaml_quote(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 2);
    out.push('"');
    for ch in value.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '"' => out.push_str("\\\""),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// 为没有 mihomo inspect 入口点的内核，从编译后文档构建的
/// mihomo 兼容 `inspectResult` 载荷。
#[cfg(any(target_os = "linux", target_os = "android"))]
fn inspect_groups_payload_from_raw(
    config_raw_json: &str,
    exclude_not_selectable: bool,
) -> Option<String> {
    let document: serde_json::Value = serde_json::from_str(config_raw_json).ok()?;
    let groups = document.get("proxy-groups")?.as_array()?;
    let mut yaml = String::new();
    for group in groups {
        let object = group.as_object()?;
        let name = object.get("name")?.as_str()?;
        let kind = object
            .get("type")
            .and_then(|value| value.as_str())
            .unwrap_or("");
        if exclude_not_selectable && kind != "select" {
            continue;
        }
        yaml.push_str("- name: ");
        yaml.push_str(&yaml_quote(name));
        yaml.push_str("\n  type: ");
        yaml.push_str(&yaml_quote(kind));
        yaml.push_str("\n  proxies: []\n  now: \"\"\n");
    }
    let payload = serde_json::json!({ "success": true, "payload": yaml });
    serde_json::to_string(&payload).ok()
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub(crate) fn inspect_compiled_groups_from_raw(
    config_raw_json: &str,
    _profile_dir: &str,
    exclude_not_selectable: bool,
) -> Option<String> {
    inspect_groups_payload_from_raw(config_raw_json, exclude_not_selectable)
}

/// # Safety
/// 调用方必须传入有效的、以 null 结尾的 UTF-8 JSON 字符串。
/// 返回以 Rust 分配的 CString 形式给出的 CompileRawResult JSON 字符串，
/// 必须用 override_free_string 释放。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_compile_raw(request_json: *const c_char) -> *mut c_char {
    if request_json.is_null() {
        return error_cstring("read raw compile request: null pointer").into_raw();
    }
    let json_str = match unsafe { CStr::from_ptr(request_json) }.to_str() {
        Ok(s) => s,
        Err(err) => {
            return error_cstring(format!("read raw compile request: {err}")).into_raw()
        }
    };
    let request: CompileRequest = match serde_json::from_str(json_str) {
        Ok(r) => r,
        Err(err) => {
            return error_cstring(format!("decode raw compile request: {err}"))
                .into_raw()
        }
    };
    let response = match compile_raw_request(request) {
        Ok(result) => serde_json::to_string(&result)
            .unwrap_or_else(|_| compile_raw_error_json("raw compile result encode failed")),
        Err(err) => compile_raw_error_json(err),
    };
    CString::new(response).unwrap_or_default().into_raw()
}

/// # Safety
/// 调用方必须传入有效的、以 null 结尾的 UTF-8 JSON 字符串。
/// `error_out` 可以为 null。当其非 null 且发生错误时，本函数将一个
/// Rust 分配的 C 字符串存入 `*error_out`，该字符串必须由
/// `override_free_string` 释放。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_compile_config_raw(
    request_json: *const c_char,
    error_out: *mut *mut c_char,
) -> *mut c_char {
    if !error_out.is_null() {
        unsafe { *error_out = std::ptr::null_mut() };
    }

    if request_json.is_null() {
        set_error_out(error_out, "read raw compile request: null pointer");
        return std::ptr::null_mut();
    }

    let json_str = match unsafe { CStr::from_ptr(request_json) }.to_str() {
        Ok(s) => s,
        Err(err) => {
            set_error_out(error_out, format!("read raw compile request: {err}"));
            return std::ptr::null_mut();
        }
    };

    let request: CompileRequest = match serde_json::from_str(json_str) {
        Ok(r) => r,
        Err(err) => {
            set_error_out(error_out, format!("decode raw compile request: {err}"));
            return std::ptr::null_mut();
        }
    };

    match compile_raw_request(request) {
        Ok(result) => CString::new(result.config_raw).unwrap_or_default().into_raw(),
        Err(err) => {
            set_error_out(error_out, err);
            std::ptr::null_mut()
        }
    }
}

/// # Safety
/// 调用方必须传入有效的、以 null 结尾的 UTF-8 JSON 字符串。
/// `config_raw_out` / `error_out` 可以为 null；非 null 时本函数写入的
/// Rust 分配字符串必须用 `override_free_string` 释放。
///
/// 返回一个 Rust 分配的摘要 JSON 字符串（正常代码路径上绝不为 null）。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_compile_summary_and_config(
    request_json: *const c_char,
    config_raw_out: *mut *mut c_char,
    error_out: *mut *mut c_char,
) -> *mut c_char {
    if !config_raw_out.is_null() {
        unsafe { *config_raw_out = std::ptr::null_mut() };
    }
    if !error_out.is_null() {
        unsafe { *error_out = std::ptr::null_mut() };
    }

    if request_json.is_null() {
        let message = "read raw compile request: null pointer".to_string();
        set_error_out(error_out, &message);
        return summary_error_json(message).into_raw();
    }

    let json_str = match unsafe { CStr::from_ptr(request_json) }.to_str() {
        Ok(s) => s,
        Err(err) => {
            let message = format!("read raw compile request: {err}");
            set_error_out(error_out, &message);
            return summary_error_json(message).into_raw();
        }
    };

    let request: CompileRequest = match serde_json::from_str(json_str) {
        Ok(r) => r,
        Err(err) => {
            let message = format!("decode raw compile request: {err}");
            set_error_out(error_out, &message);
            return summary_error_json(message).into_raw();
        }
    };

    match compile_raw_summary_and_config(request) {
        Ok((summary_json, config_raw, warnings)) => {
            if !config_raw_out.is_null() {
                unsafe {
                    *config_raw_out = CString::new(config_raw).unwrap_or_default().into_raw();
                }
            }
            let mut summary = summary_json;
            if !warnings.is_empty() {
                // 尽力追加警告，不改变成功语义。
                if let Ok(mut value) = serde_json::from_str::<JsonValue>(&summary) {
                    if let Some(obj) = value.as_object_mut()
                        && let Some(existing) = obj.get_mut("warnings").and_then(|v| v.as_array_mut()) {
                            for warning in warnings {
                                existing.push(JsonValue::String(warning));
                            }
                        }
                    if let Ok(encoded) = serde_json::to_string(&value) {
                        summary = encoded;
                    }
                }
            }
            CString::new(summary).unwrap_or_default().into_raw()
        }
        Err(message) => {
            set_error_out(error_out, &message);
            summary_error_json(message).into_raw()
        }
    }
}

/// # Safety
/// 调用方必须传入有效的、以 null 结尾的 UTF-8 JSON 字符串。
/// 返回一个 Rust 分配的 `NativeInspectResult` JSON 字符串，必须用
/// `override_free_string` 释放。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_compile_inspect_tun_route_exclude_address(
    request_json: *const c_char,
) -> *mut c_char {
    if request_json.is_null() {
        return CString::new(encode_inspect_error(
            "read raw compile request: null pointer",
        ))
        .unwrap_or_default()
        .into_raw();
    }

    let json_str = match unsafe { CStr::from_ptr(request_json) }.to_str() {
        Ok(s) => s,
        Err(err) => {
            return CString::new(encode_inspect_error(format!(
                "read raw compile request: {err}"
            )))
            .unwrap_or_default()
            .into_raw();
        }
    };

    let request: CompileRequest = match serde_json::from_str(json_str) {
        Ok(r) => r,
        Err(err) => {
            return CString::new(encode_inspect_error(format!(
                "decode raw compile request: {err}"
            )))
            .unwrap_or_default()
            .into_raw();
        }
    };

    let result_json = match compile_inspect_tun_route_exclude_address_json(request) {
        Ok(payload) => payload,
        Err(err) => encode_inspect_error(err),
    };

    CString::new(result_json).unwrap_or_default().into_raw()
}

/// # Safety
/// 调用方必须为 request/profile_dir 传入有效的 UTF-8 C 字符串，并用
/// `override_free_string` 释放返回的字符串。
#[cfg(any(target_os = "linux", target_os = "android"))]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_compile_and_inspect_groups(
    request_json: *const c_char,
    _profile_dir: *const c_char,
    exclude_not_selectable: c_int,
) -> *mut c_char {
    if request_json.is_null() {
        return CString::new(encode_inspect_error(
            "read raw compile request: null pointer",
        ))
        .unwrap_or_default()
        .into_raw();
    }

    let json_str = match unsafe { CStr::from_ptr(request_json) }.to_str() {
        Ok(s) => s,
        Err(err) => {
            return CString::new(encode_inspect_error(format!(
                "read raw compile request: {err}"
            )))
            .unwrap_or_default()
            .into_raw();
        }
    };

    let request: CompileRequest = match serde_json::from_str(json_str) {
        Ok(r) => r,
        Err(err) => {
            return CString::new(encode_inspect_error(format!(
                "decode raw compile request: {err}"
            )))
            .unwrap_or_default()
            .into_raw();
        }
    };

    let config_raw = match compile_root_config_raw(request) {
        Ok(value) => value,
        Err(err) => {
            return CString::new(encode_inspect_error(err))
                .unwrap_or_default()
                .into_raw();
        }
    };

    let response = inspect_groups_payload_from_raw(&config_raw, exclude_not_selectable != 0)
        .unwrap_or_else(|| encode_inspect_error("inspect compiled groups failed"));
    CString::new(response).unwrap_or_default().into_raw()
}

/// # Safety
/// 调用方必须传入有效的 UTF-8 请求字符串，并用 `override_free_string`
/// 释放返回的字符串。
#[cfg(any(target_os = "linux", target_os = "android"))]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_compile_and_inspect_group_names(
    request_json: *const c_char,
    exclude_not_selectable: c_int,
) -> *mut c_char {
    if request_json.is_null() {
        return std::ptr::null_mut();
    }

    let json_str = match unsafe { CStr::from_ptr(request_json) }.to_str() {
        Ok(s) => s,
        Err(_) => return std::ptr::null_mut(),
    };

    let request: CompileRequest = match serde_json::from_str(json_str) {
        Ok(r) => r,
        Err(_) => return std::ptr::null_mut(),
    };

    let config_raw = match compile_root_config_raw(request) {
        Ok(value) => value,
        Err(_) => return std::ptr::null_mut(),
    };

    inspect_group_names_from_raw(&config_raw, exclude_not_selectable != 0)
        .and_then(|s| CString::new(s).ok().map(CString::into_raw))
        .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// 调用方必须传入有效的 UTF-8 编译后 configRaw JSON，并用
/// `override_free_string` 释放返回的字符串。
#[cfg(any(target_os = "linux", target_os = "android"))]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_inspect_compiled_group_names(
    config_raw_json: *const c_char,
    exclude_not_selectable: c_int,
) -> *mut c_char {
    if config_raw_json.is_null() {
        return std::ptr::null_mut();
    }

    let config_raw = match unsafe { CStr::from_ptr(config_raw_json) }.to_str() {
        Ok(s) => s,
        Err(_) => return std::ptr::null_mut(),
    };
    inspect_compiled_group_names_from_raw(config_raw, exclude_not_selectable != 0)
        .and_then(|s| CString::new(s).ok().map(CString::into_raw))
        .unwrap_or(std::ptr::null_mut())
}

/// # Safety
/// 调用方必须传入有效的 UTF-8 编译后 configRaw JSON，并用
/// `override_free_string` 释放返回的字符串。
#[cfg(any(target_os = "linux", target_os = "android"))]
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_inspect_compiled_groups(
    config_raw_json: *const c_char,
    profile_dir: *const c_char,
    exclude_not_selectable: c_int,
) -> *mut c_char {
    if config_raw_json.is_null() {
        return std::ptr::null_mut();
    }

    let config_raw = match unsafe { CStr::from_ptr(config_raw_json) }.to_str() {
        Ok(s) => s,
        Err(_) => return std::ptr::null_mut(),
    };
    let profile_dir_str = if profile_dir.is_null() {
        ""
    } else {
        unsafe { CStr::from_ptr(profile_dir) }.to_str().unwrap_or_default()
    };
    inspect_compiled_groups_from_raw(config_raw, profile_dir_str, exclude_not_selectable != 0)
        .and_then(|s| CString::new(s).ok().map(CString::into_raw))
        .unwrap_or(std::ptr::null_mut())
}

fn error_cstring(message: impl Into<String>) -> CString {
    CString::new(compile_raw_error_json(message)).unwrap_or_default()
}

fn compile_raw_summary_and_config(
    request: CompileRequest,
) -> Result<(String, String, Vec<String>), String> {
    let compiled = compile_root(&request)?;
    let mut warnings = compiled.warnings;
    let config_raw = serde_json::to_string(&compiled.root)
        .map_err(|err| format!("encode raw config json: {err}"))?;
    let fingerprint = fingerprint_for(request.profile_uuid.as_bytes(), config_raw.as_bytes());
    let (tun_include_package, tun_exclude_package, extract_warnings) =
        extract_tun_packages(&compiled.root);
    warnings.extend(extract_warnings);

    let summary = CompileRawSummary {
        success: true,
        fingerprint,
        warnings,
        error: None,
        tun_include_package,
        tun_exclude_package,
    };

    let summary_json = serde_json::to_string(&summary)
        .unwrap_or_else(|_| summary_error_json_string("compile raw summary encode failed"));
    Ok((summary_json, config_raw, Vec::new()))
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub(crate) fn compile_summary_and_config_json(
    request: CompileRequest,
) -> Result<(String, String), String> {
    let (summary, config_raw, _warnings) = compile_raw_summary_and_config(request)?;
    Ok((summary, config_raw))
}

pub(crate) fn compile_inspect_tun_route_exclude_address_json(
    request: CompileRequest,
) -> Result<String, String> {
    let compiled = compile_root(&request)?;
    let addresses = extract_tun_route_exclude_address(&compiled.root)?;
    let payload = serde_json::to_string(&addresses)
        .map_err(|err| format!("encode tun route-exclude-address payload: {err}"))?;
    let result = NativeInspectResult {
        success: true,
        payload,
        error: None,
    };
    serde_json::to_string(&result).map_err(|err| format!("encode inspect result: {err}"))
}

fn extract_tun_packages(root: &JsonValue) -> (Vec<String>, Vec<String>, Vec<String>) {
    let mut warnings = Vec::new();
    let mut include = Vec::new();
    let mut exclude = Vec::new();

    let Some(tun) = root.get("tun") else {
        return (include, exclude, warnings);
    };
    let Some(tun_obj) = tun.as_object() else {
        warnings.push("inspect tun packages failed: tun is not an object".to_string());
        return (include, exclude, warnings);
    };

    collect_package_list(tun_obj, "include-package", &mut include, &mut warnings);
    collect_package_list(tun_obj, "exclude-package", &mut exclude, &mut warnings);

    (include, exclude, warnings)
}

fn collect_package_list(
    tun_obj: &JsonMap<String, JsonValue>,
    key: &str,
    out: &mut Vec<String>,
    warnings: &mut Vec<String>,
) {
    let Some(value) = tun_obj.get(key) else {
        return;
    };
    match value {
        JsonValue::Array(items) => {
            for item in items {
                if let Some(s) = item.as_str() {
                    if !s.trim().is_empty() {
                        out.push(s.to_string());
                    }
                } else {
                    warnings.push(format!(
                        "inspect tun packages failed: {key} contains non-string value"
                    ));
                }
            }
        }
        JsonValue::String(s) => {
            if !s.trim().is_empty() {
                out.push(s.to_string());
            }
        }
        _ => warnings.push(format!(
            "inspect tun packages failed: {key} is not a list or string"
        )),
    }
}

fn extract_tun_route_exclude_address(root: &JsonValue) -> Result<Vec<String>, String> {
    let Some(tun) = root.get("tun") else {
        return Ok(Vec::new());
    };
    let tun_obj = tun
        .as_object()
        .ok_or_else(|| "tun is not an object".to_string())?;
    let Some(value) = tun_obj.get("route-exclude-address") else {
        return Ok(Vec::new());
    };

    let mut result = Vec::new();
    match value {
        JsonValue::Array(items) => {
            for item in items {
                let s = item
                    .as_str()
                    .ok_or_else(|| "route-exclude-address contains non-string value".to_string())?;
                if !s.trim().is_empty() {
                    result.push(s.to_string());
                }
            }
        }
        JsonValue::String(s) => {
            if !s.trim().is_empty() {
                result.push(s.to_string());
            }
        }
        _ => {
            return Err("route-exclude-address is not a list or string".to_string());
        }
    }
    Ok(result)
}

pub(crate) fn encode_inspect_error(message: impl Into<String>) -> String {
    let result = NativeInspectResult {
        success: false,
        payload: String::new(),
        error: Some(message.into()),
    };
    serde_json::to_string(&result)
        .unwrap_or_else(|_| "{\"success\":false,\"payload\":\"\",\"error\":\"native inspect failed\"}".to_string())
}

fn summary_error_json(message: impl Into<String>) -> CString {
    CString::new(summary_error_json_string(message)).unwrap_or_default()
}

pub(crate) fn summary_error_json_string(message: impl Into<String>) -> String {
    let summary = CompileRawSummary {
        success: false,
        fingerprint: String::new(),
        warnings: Vec::new(),
        error: Some(message.into()),
        tun_include_package: Vec::new(),
        tun_exclude_package: Vec::new(),
    };
    serde_json::to_string(&summary).unwrap_or_else(|_| {
        "{\"success\":false,\"fingerprint\":\"\",\"warnings\":[],\"error\":\"compile raw config failed\",\"tunIncludePackage\":[],\"tunExcludePackage\":[]}".to_string()
    })
}

fn set_error_out(error_out: *mut *mut c_char, message: impl Into<String>) {
    if error_out.is_null() {
        return;
    }
    let msg = CString::new(message.into()).unwrap_or_default().into_raw();
    unsafe {
        *error_out = msg;
    }
}

/// # Safety
/// 调用方必须传入此前由 override_compile_raw 返回的指针。
/// 传入任何其他指针或空指针均属未定义行为。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn override_free_string(s: *mut c_char) {
    if !s.is_null() {
        drop(unsafe { CString::from_raw(s) });
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::{Arc, Barrier};
    use std::thread;
    use std::time::Duration;

    use super::with_compile_lock;

    #[test]
    fn compile_lock_serializes_concurrent_requests() {
        let ready = Arc::new(Barrier::new(8));
        let active = Arc::new(AtomicUsize::new(0));
        let peak = Arc::new(AtomicUsize::new(0));
        let mut workers = Vec::new();

        for _ in 0..8 {
            let ready = Arc::clone(&ready);
            let active = Arc::clone(&active);
            let peak = Arc::clone(&peak);
            workers.push(thread::spawn(move || {
                ready.wait();
                with_compile_lock(|| {
                    let current = active.fetch_add(1, Ordering::SeqCst) + 1;
                    peak.fetch_max(current, Ordering::SeqCst);
                    thread::sleep(Duration::from_millis(5));
                    active.fetch_sub(1, Ordering::SeqCst);
                    Ok(())
                })
                .expect("serialized compile work");
            }));
        }

        for worker in workers {
            worker.join().expect("join compile worker");
        }
        assert_eq!(peak.load(Ordering::SeqCst), 1);
    }

    #[test]
    fn compile_lock_recovers_after_panic() {
        let panic = std::panic::catch_unwind(|| {
            let _ = with_compile_lock::<()>(|| panic!("compile panic"));
        });
        assert!(panic.is_err());
        assert_eq!(with_compile_lock(|| Ok("recovered")), Ok("recovered"));
    }
}
