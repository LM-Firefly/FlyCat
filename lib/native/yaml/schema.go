package profileyaml

import (
	"fmt"
	"strconv"
	"strings"

	"go.yaml.in/yaml/v3"
)

//go:generate go run ./internal/genschema ../../../mihomo/mihomo/config/config.go

// 生成的 schema 只描述目标位置，绝不描述取值。在别名/合并解析之后
// 遵循它，且不在 patch 中补齐缺失字段。
type schema interface {
	child(key string, override bool) schema
}

type object map[string]schema
type sequence struct{ item schema }
type dictionary struct{ value schema }
type decoder func(*yaml.Node) (any, error)

func (s object) child(key string, override bool) schema {
	if override {
		key = baseKey(key)
	}
	return s[key]
}

func (s dictionary) child(string, bool) schema { return s.value }
func (sequence) child(string, bool) schema     { return nil }
func (decoder) child(string, bool) schema      { return nil }

func scalar[T any]() decoder {
	return func(n *yaml.Node) (any, error) {
		var value T
		// 大型规则列表几乎全是字符串。避免为每个普通字符串都创建一个
		// decoder；显式 tag 仍需校验。
		if _, ok := any(value).(string); ok && n.Style&yaml.TaggedStyle == 0 {
			return n.Value, nil
		}
		err := n.Decode(&value)
		return value, err
	}
}

// 仅在 schema 查找上与 compiler/patch/keys.rs 保持一致。Rust 仍需看到
// 原始 key，以区分 replace、merge、force 与列表操作。
func baseKey(key string) string {
	if len(key) >= 2 && key[0] == '<' && key[len(key)-1] == '>' {
		return key[1 : len(key)-1]
	}
	for _, suffix := range []string{"-start", "-end", "-merge", "-force"} {
		if base, ok := strings.CutSuffix(key, suffix); ok && base != "" {
			return base
		}
	}
	if base, ok := strings.CutPrefix(key, "+"); ok {
		return base
	}
	return strings.TrimSuffix(key, "+")
}

func init() {
	// RawConfig 把它们留作 map[string]any。下游 provider decoder
	// 使用 WeaklyTypedInput；reality short-id 实际是不透明的十六进制字符串。
	providers := dictionary{object{"path": decoder(providerPath)}}
	rawConfig["proxy-providers"] = providers
	rawConfig["rule-providers"] = providers
	rawConfig["proxies"] = sequence{object{"reality-opts": object{"short-id": scalar[string]()}}}
}

func providerPath(n *yaml.Node) (any, error) {
	var value any
	if err := n.Decode(&value); err != nil {
		return nil, err
	}
	switch v := value.(type) {
	case int, int64, uint64:
		return fmt.Sprint(v), nil
	case float64:
		return strconv.FormatFloat(v, 'f', -1, 64), nil
	}
	return value, nil
}
