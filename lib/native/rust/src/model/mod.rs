//! 覆盖编译器跨模块共享的数据类型。
//!
//! 按职责划分：与应用交换的请求/响应信封、补丁引擎的 key 修饰词汇，以及用于排序与合并规则的配置 schema 标识符。

pub mod patch;
pub mod request;
pub mod schema;

pub use patch::{ParsedKey, PatchModifier, PatchOperations};
pub use request::{
    CliMode, CompileRawResult, CompileRequest, CompileResult, LoadedOverride, OverrideSpec,
    REQUEST_SCHEMA_VERSION,
};
pub use schema::{FieldBehavior, ListStyle, SchemaId};
