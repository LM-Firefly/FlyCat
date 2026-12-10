//go:build !android

// 开发用 CLI 与宿主测试使用同一个解析器，且不需要宿主 C 工具链。
package main

import (
	"fmt"
	"io"
	"os"

	"flycat/profileyaml"
)

func main() {
	if len(os.Args) != 2 {
		fmt.Fprintln(os.Stderr, "expected one YAML operation")
		os.Exit(1)
	}
	input, err := io.ReadAll(os.Stdin)
	if err == nil {
		var output []byte
		output, err = profileyaml.Convert(input, os.Args[1])
		if err == nil {
			_, err = os.Stdout.Write(output)
		}
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
