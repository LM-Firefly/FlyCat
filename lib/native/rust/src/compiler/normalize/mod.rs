//! 把编译后的 JSON 树转换为交给内核的 YAML 文档。
//!
//! 除类型映射外，这里还修正键顺序：schema 已知的字段按文档顺序输出，
//! 其余按映射顺序跟随。
//!
//! 树是被消费而非借用 —— 字符串移动进 YAML 文档而不是被克隆，
//! 对大订阅来说可省去一整份配置拷贝。

use serde_json::{Map as JsonMap, Value as JsonValue};
use noyalib::{Mapping as YamlMapping, Value as YamlValue};

use crate::compiler::schema::ordered_keys;
use crate::model::SchemaId;

/// 把编译后的 JSON 树转换为交给内核的 YAML 文档：先输出 schema 顺序的 JSON，
/// 再走 Go marshal 路径（与内核一致的 YAML emitter、精确的数字拼写）。
pub fn encode_root(root: JsonValue) -> Result<String, String> {
    let ordered = serde_json::to_string(&normalize_root(root)).map_err(|err| err.to_string())?;
    crate::engine::yaml::stringify_json_to_yaml_string(&ordered)
}

pub fn normalize_root(value: JsonValue) -> YamlValue {
    normalize_object_with_schema(value, SchemaId::Root)
}

fn normalize_object_with_schema(value: JsonValue, schema: SchemaId) -> YamlValue {
    let mut object = match value {
        JsonValue::Object(object) => object,
        other => return normalize_generic_value(other),
    };

    let mut mapping = YamlMapping::new();
    // 先把 schema 键取出，剩下的就恰好是未知键，因此尾部循环无需
    // 对 schema 列表做成员检测。
    for key in ordered_keys(schema) {
        if let Some(field_value) = object.remove(*key) {
            mapping.insert(
                (*key).to_string(),
                normalize_field_value(schema, key, field_value),
            );
        }
    }

    // serde_json 默认的 Map 本身就按键有序。
    for (key, field_value) in object {
        mapping.insert(key, normalize_generic_value(field_value));
    }

    YamlValue::Mapping(mapping)
}

fn normalize_field_value(schema: SchemaId, key: &str, value: JsonValue) -> YamlValue {
    match (schema, key) {
        (SchemaId::Root, "dns") => normalize_object_with_schema(value, SchemaId::Dns),
        (SchemaId::Root, "external-controller-cors") => {
            normalize_object_with_schema(value, SchemaId::ExternalControllerCors)
        }
        (SchemaId::Root, "profile") => normalize_object_with_schema(value, SchemaId::Profile),
        (SchemaId::Root, "tun") => normalize_object_with_schema(value, SchemaId::Tun),
        (SchemaId::Root, "sniffer") => normalize_object_with_schema(value, SchemaId::Sniffer),
        (SchemaId::Root, "geox-url") => normalize_object_with_schema(value, SchemaId::GeoxUrl),
        (SchemaId::Root, "clash-for-android") => normalize_object_with_schema(value, SchemaId::App),
        (SchemaId::Dns, "fallback-filter") => {
            normalize_object_with_schema(value, SchemaId::DnsFallbackFilter)
        }
        (SchemaId::Sniffer, "sniff") => normalize_object_with_schema(value, SchemaId::Sniff),
        (SchemaId::Sniff, "HTTP") | (SchemaId::Sniff, "TLS") | (SchemaId::Sniff, "QUIC") => {
            normalize_object_with_schema(value, SchemaId::Protocol)
        }
        (SchemaId::Root, "proxies") => normalize_object_list(value, SchemaId::ProxyItem),
        (SchemaId::Root, "proxy-groups") => normalize_object_list(value, SchemaId::ProxyGroupItem),
        (SchemaId::Root, "rule-providers") | (SchemaId::Root, "proxy-providers") => {
            normalize_object_map(value, Some(SchemaId::ProviderItem))
        }
        (SchemaId::Root, "hosts") | (SchemaId::Root, "sub-rules") => {
            normalize_object_map(value, None)
        }
        _ => normalize_generic_value(value),
    }
}

fn normalize_object_list(value: JsonValue, item_schema: SchemaId) -> YamlValue {
    let items = match value {
        JsonValue::Array(items) => items,
        other => return normalize_generic_value(other),
    };
    YamlValue::Sequence(
        items
            .into_iter()
            .map(|item| normalize_object_with_schema(item, item_schema))
            .collect(),
    )
}

fn normalize_object_map(value: JsonValue, item_schema: Option<SchemaId>) -> YamlValue {
    let object = match value {
        JsonValue::Object(object) => object,
        other => return normalize_generic_value(other),
    };

    let mut mapping = YamlMapping::new();
    for (key, field_value) in object {
        let normalized = match item_schema {
            Some(schema) if field_value.is_object() => {
                normalize_object_with_schema(field_value, schema)
            }
            _ => normalize_generic_value(field_value),
        };
        mapping.insert(key, normalized);
    }
    YamlValue::Mapping(mapping)
}

pub fn normalize_generic_value(value: JsonValue) -> YamlValue {
    match value {
        JsonValue::Null => YamlValue::Null,
        JsonValue::Bool(value) => YamlValue::Bool(value),
        JsonValue::Number(value) => normalize_number(&value),
        JsonValue::String(value) => YamlValue::String(value),
        JsonValue::Array(items) => {
            YamlValue::Sequence(items.into_iter().map(normalize_generic_value).collect())
        }
        JsonValue::Object(object) => normalize_generic_object(object),
    }
}

fn normalize_generic_object(object: JsonMap<String, JsonValue>) -> YamlValue {
    let mut mapping = YamlMapping::new();
    for (key, field_value) in object {
        mapping.insert(key, normalize_generic_value(field_value));
    }
    YamlValue::Mapping(mapping)
}

fn normalize_number(value: &serde_json::Number) -> YamlValue {
    if let Some(number) = value.as_i64() {
        return YamlValue::Number(number.into());
    }
    if let Some(number) = value.as_u64() {
        return YamlValue::Number(number.into());
    }
    if let Some(number) = value.as_f64() {
        return YamlValue::Number(number.into());
    }
    YamlValue::Null
}
