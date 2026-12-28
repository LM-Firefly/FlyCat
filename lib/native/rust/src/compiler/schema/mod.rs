//! 配置 schema：字段行为与键顺序。

pub mod behavior;
pub mod order;

pub use behavior::field_behavior;
pub use order::ordered_keys;
