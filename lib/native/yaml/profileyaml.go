// Package profileyaml 在 Mihomo 配置文件与 YAML 片段和 JSON 之间相互转换。
package profileyaml

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"

	"go.yaml.in/yaml/v3"
)

// Convert 由 Android C ABI 与 host CLI 共享。通用 YAML 没有
// 配置文件 schema；只有 override 可以解释键修饰符。
func Convert(input []byte, mode string) ([]byte, error) {
	var target schema
	switch mode {
	case "marshal":
		return Marshal(input)
	case "profile", "override":
		target = rawConfig
	case "parse":
	default:
		return nil, fmt.Errorf("unknown YAML operation %q", mode)
	}
	var document yaml.Node
	if err := yaml.Unmarshal(input, &document); err != nil {
		return nil, err
	}
	var aliases bool
	if err := prepare(&document, &aliases); err != nil {
		return nil, err
	}
	if aliases {
		// 解码器的别名预算与循环检测是文档级的。
		// 在将各个映射投影为 JSON 之前先验证。
		var validated any
		if err := document.Decode(&validated); err != nil {
			return nil, err
		}
	}
	value, err := project(&document, target, mode == "override")
	if err != nil {
		return nil, err
	}
	return json.Marshal(value)
}

func prepare(node *yaml.Node, aliases *bool) error {
	switch node.Kind {
	case yaml.AliasNode:
		*aliases = true
	case yaml.ScalarNode:
		if node.ShortTag() == "!!timestamp" {
			if node.Style&yaml.TaggedStyle != 0 {
				var validated string
				if err := node.Decode(&validated); err != nil {
					return err
				}
			}
			// JSON 没有时间戳类型。保留 YAML 拼写，包括映射键和别名中，
			// 而不是格式化为 time.Time。
			node.Tag = "!!str"
		}
	default:
		for _, child := range node.Content {
			if err := prepare(child, aliases); err != nil {
				return err
			}
		}
	}
	return nil
}

func project(node *yaml.Node, target schema, override bool) (any, error) {
	for node.Kind == yaml.AliasNode {
		node = node.Alias
	}
	switch node.Kind {
	case 0:
		return nil, nil // 空 YAML 流。
	case yaml.DocumentNode:
		return project(node.Content[0], target, override)
	case yaml.MappingNode:
		// 让 yaml.v3 处理重复键检查与合并优先级，同时在合并后
		// 保留标量节点以便做路径特定的转换。
		// Mihomo 用字符串键解码 provider 及其他配置映射。
		// 将键解析为 any 会把名为 00123 的 provider 变成 83。
		var fields map[string]yaml.Node
		if err := node.Decode(&fields); err != nil {
			return nil, err
		}
		object := make(map[string]any, len(fields))
		for name, child := range fields {
			var field schema
			if target != nil {
				field = target.child(name, override)
			}
			value, err := project(&child, field, override)
			if err != nil {
				return nil, err
			}
			object[name] = value
		}
		return object, nil
	case yaml.SequenceNode:
		listType, _ := target.(sequence)
		list := make([]any, len(node.Content))
		for i, child := range node.Content {
			value, err := project(child, listType.item, override)
			if err != nil {
				return nil, err
			}
			list[i] = value
		}
		return list, nil
	case yaml.ScalarNode:
		return projectScalar(node, target)
	default:
		return nil, fmt.Errorf("line %d: unsupported YAML node kind %d", node.Line, node.Kind)
	}
}

func projectScalar(node *yaml.Node, target schema) (any, error) {
	tag := node.ShortTag()
	if decode, ok := target.(decoder); ok && tag != "!!null" {
		if value, err := decode(node); err == nil {
			return value, nil
		}
		// 稀疏补丁仍可能替换此值。把验证留给内核，
		// 而不是丢弃它或编造默认值。
	}
	if tag == "!!str" {
		return node.Value, nil
	}
	var value any
	if err := node.Decode(&value); err != nil {
		return nil, err
	}
	if _, isFloat := value.(float64); isFloat {
		// 如果 YAML 将十进制解析为浮点，保留十进制拼写
		// 而不是舍入为 float64（包括超出 uint64 的整数）。
		decimal := strings.TrimPrefix(strings.ReplaceAll(node.Value, "_", ""), "+")
		if decimal != "" && (decimal[0] == '-' || decimal[0] >= '0' && decimal[0] <= '9') && json.Valid([]byte(decimal)) {
			return json.Number(decimal), nil
		}
	}
	return value, nil
}

// Marshal 保留调用者的 schema 顺序与精确的 JSON 数字。解码为
// map[string]any 会在 yaml.v3 看到键之前丢失该顺序。
func Marshal(input []byte) ([]byte, error) {
	decoder := json.NewDecoder(bytes.NewReader(input))
	decoder.UseNumber()
	root, err := readNode(decoder)
	if err != nil {
		return nil, err
	}
	if _, err := decoder.Token(); err != io.EOF {
		if err == nil {
			err = errors.New("expected a single JSON document")
		}
		return nil, err
	}
	return yaml.Marshal(root)
}

func readNode(decoder *json.Decoder) (*yaml.Node, error) {
	token, err := decoder.Token()
	if err != nil {
		return nil, err
	}
	node := &yaml.Node{Kind: yaml.ScalarNode}
	switch value := token.(type) {
	case json.Delim:
		node.Kind = yaml.MappingNode
		if value == '[' {
			node.Kind = yaml.SequenceNode
		}
		for decoder.More() {
			child, err := readNode(decoder)
			if err != nil {
				return nil, err
			}
			node.Content = append(node.Content, child)
		}
		_, err = decoder.Token() // 匹配的闭合定界符
	case string:
		node.SetString(value)
	case json.Number:
		node.Value = value.String()
		if tag := node.ShortTag(); tag != "!!int" && tag != "!!float" {
			return nil, fmt.Errorf("JSON number %q cannot be represented as a yaml.v3 number", value)
		}
	case bool:
		node.Value = fmt.Sprint(value)
	case nil:
		node.Value = "null"
	}
	return node, err
}
