// 逐步要求 unsafe fn 内部显式书写 unsafe 块。
// 用 `warn`（而非 `deny`），以便对约 38 个 JNI 导出做增量整改。
#![warn(unsafe_op_in_unsafe_fn)]

pub mod cli;
pub mod compiler;
pub mod engine;
pub mod host;
pub mod io;
#[cfg(any(target_os = "linux", target_os = "android"))]
pub mod jni;
pub mod model;

pub use cli::run_cli;

#[cfg(test)]
mod tests;
