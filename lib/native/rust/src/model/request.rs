//! 与应用交换的 JSON 信封（JNI / C ABI / CLI）。

use serde::{Deserialize, Serialize};

pub const REQUEST_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CompileRequest {
    #[serde(default = "default_request_schema_version")]
    pub schema_version: u32,
    pub profile_uuid: String,
    pub profile_path: String,
    #[serde(default)]
    pub overrides: Vec<OverrideSpec>,
    #[serde(default)]
    pub output_path: String,
    #[serde(default)]
    pub age_secret_key: Option<String>,
    /// Disable-all override：源内容原样返回（在后续任务中处理；字段先
    /// 在此携带，以便 JSON 信封与应用一致）。
    #[serde(default)]
    pub passthrough: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CompileResult {
    pub success: bool,
    pub fingerprint: String,
    pub final_yaml: String,
    pub warnings: Vec<String>,
    pub error: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CompileRawResult {
    pub success: bool,
    pub fingerprint: String,
    pub config_raw: String,
    pub warnings: Vec<String>,
    pub error: Option<String>,
}

#[derive(Debug, Deserialize, Serialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct OverrideSpec {
    pub path: String,
    pub ext: String,
}

#[derive(Debug, Clone)]
pub struct LoadedOverride {
    pub path: String,
    pub ext: String,
    pub content: String,
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum CliMode {
    Preview,
    Compile,
}

fn default_request_schema_version() -> u32 {
    REQUEST_SCHEMA_VERSION
}
