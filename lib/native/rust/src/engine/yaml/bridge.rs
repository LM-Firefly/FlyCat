//! Android 在应用进程中使用 go-yaml。宿主工具使用 stdin/stdout，而不是链接
//! 第二个宿主相关的 C ABI（尤其是 MSVC 与 MinGW）。

use std::ffi::CStr;

#[cfg(target_os = "android")]
pub fn convert(input: &str, mode: &CStr) -> Result<String, String> {
    use std::ffi::{c_char, c_int, c_void};

    unsafe extern "C" {
        fn profile_yaml_convert(
            data: *const u8,
            len: usize,
            mode: *const c_char,
            failed: *mut c_int,
        ) -> *mut c_char;
        fn free(ptr: *mut c_void);
    }

    let mut failed = 0;
    // SAFETY: input 与 failed 在同步调用期间保持存活。C.CString 返回一个
    // 以 NUL 结尾的 malloc 分配；必须用 libc 而非 Rust 分配器释放。
    let text = unsafe {
        let ptr = profile_yaml_convert(input.as_ptr(), input.len(), mode.as_ptr(), &mut failed);
        let result = CStr::from_ptr(ptr).to_string_lossy().into_owned();
        free(ptr.cast());
        result
    };
    if failed == 0 { Ok(text) } else { Err(text) }
}

#[cfg(not(target_os = "android"))]
pub fn convert(input: &str, mode: &CStr) -> Result<String, String> {
    use std::io::Write;
    use std::process::{Command, Stdio};

    let mut child = Command::new(env!("PROFILE_YAML_TOOL"))
        .arg(mode.to_str().expect("YAML operations are ASCII"))
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|err| format!("start YAML parser: {err}"))?;
    let written = child.stdin.take().unwrap().write_all(input.as_bytes());
    let output = child.wait_with_output().map_err(|err| err.to_string())?;
    if !output.status.success() {
        return Err(String::from_utf8_lossy(&output.stderr).trim().to_string());
    }
    written.map_err(|err| err.to_string())?;
    String::from_utf8(output.stdout).map_err(|err| err.to_string())
}
