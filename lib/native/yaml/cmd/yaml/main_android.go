package main

import "C"
import (
	"unsafe"

	"flycat/profileyaml"
)

// 输入仅在本次调用期间借用。由调用方释放返回的 C 字符串。
//
//export profile_yaml_convert
func profile_yaml_convert(data *C.char, length C.size_t, mode *C.char, failed *C.int) *C.char {
	result, err := profileyaml.Convert(unsafe.Slice((*byte)(unsafe.Pointer(data)), int(length)), C.GoString(mode))
	if err != nil {
		*failed = 1
		return C.CString(err.Error())
	}
	return C.CString(string(result))
}

func main() {}
