// Package tunnel exposes proxy groups, connections, providers, and traffic statistics.
package tunnel

import (
	"sync"
	"sync/atomic"
	"time"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

// connectionGeneration is a monotonic counter incremented on every join/close event.
// Pollers check this before doing expensive full queries to skip unchanged snapshots.
var connectionGeneration atomic.Uint64

// ConnectionGeneration returns the current generation counter value.
// A change since the last poll means the connection set has changed.
func ConnectionGeneration() uint64 {
	return connectionGeneration.Load()
}

// IncrConnectionGeneration increments the connection generation counter.
func IncrConnectionGeneration() {
	connectionGeneration.Add(1)
}

// QueryConnections returns a snapshot of all active connections.
func QueryConnections() *statistic.Snapshot {
	return statistic.DefaultManager.Snapshot()
}

// QueryConnectionsByIDs 仅返回所请求连接 id 的完整详情。
// 轮询器借此水合新出现的连接，而不必每出现一个新连接就重解码整张连接列表。
func QueryConnectionsByIDs(ids []string) []*statistic.TrackerInfo {
	result := make([]*statistic.TrackerInfo, 0, len(ids))
	for _, id := range ids {
		if id == "" {
			continue
		}
		if c := statistic.DefaultManager.Get(id); c != nil {
			result = append(result, c.Info())
		}
	}
	return result
}

// ConnectionOverview contains only the dynamic per-connection counters needed for list refreshes.
type ConnectionOverview struct {
	ID       string `json:"id"`
	Upload   int64  `json:"upload"`
	Download int64  `json:"download"`
}

// ConnectionOverviewSnapshot is a lightweight snapshot for connection list polling.
type ConnectionOverviewSnapshot struct {
	DownloadTotal int64                 `json:"downloadTotal"`
	UploadTotal   int64                 `json:"uploadTotal"`
	Connections   []*ConnectionOverview `json:"connections"`
	Memory        uint64                `json:"memory"`
}

// QueryConnectionsOverview returns only connection ids and counters for lightweight polling.
func QueryConnectionsOverview() *ConnectionOverviewSnapshot {
	var connections []*ConnectionOverview
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		info := c.Info()
		connections = append(connections, &ConnectionOverview{
			ID:       info.UUID.String(),
			Upload:   info.UploadTotal.Load(),
			Download: info.DownloadTotal.Load(),
		})
		return true
	})
	up, down := statistic.DefaultManager.Total()
	return &ConnectionOverviewSnapshot{
		UploadTotal:   up,
		DownloadTotal: down,
		Connections:   connections,
	}
}

// CloseConnection closes the connection identified by the given ID.
func CloseConnection(id string) bool {
	conn := statistic.DefaultManager.Get(id)
	if conn == nil {
		return false
	}

	return conn.Close() == nil
}

// CloseAllConnections closes all active connections.
func CloseAllConnections() {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
}

// ConnectionJoinEvent carries the static details needed when a connection first appears.
type ConnectionJoinEvent struct {
	ID             string    `json:"id"`
	Start          time.Time `json:"start"`
	Metadata       any       `json:"metadata"`
	Rule           string    `json:"rule"`
	RulePayload    string    `json:"rulePayload"`
	Chains         []string  `json:"chains"`
	ProviderChains []string  `json:"providerChains"`
}

// ConnectionCloseEvent 携带已关闭连接的动态计数器和匹配结果。
// 完整的元数据被省略（在加入时已交付；它是该高周转路径上最大的字段）。规则/链被保留，因为匹配可能在加入之后才最终确定。
// 包/进程/uid 被保留作为精简身份标识，以便缓存未命中的关闭事件在没有元数据块的情况下仍可归因。
type ConnectionCloseEvent struct {
	ID             string   `json:"id"`
	Upload         int64    `json:"upload"`
	Download       int64    `json:"download"`
	UploadDelta    int64    `json:"uploadDelta"`
	DownloadDelta  int64    `json:"downloadDelta"`
	Rule           string   `json:"rule"`
	RulePayload    string   `json:"rulePayload"`
	Chains         []string `json:"chains"`
	ProviderChains []string `json:"providerChains"`
	PackageName    string   `json:"packageName,omitempty"`
	ProcessName    string   `json:"process,omitempty"`
	UID            int64    `json:"uid,omitempty"`
}

// fillCloseIdentity 仅从追踪器元数据中提取 packageName/process/uid，因此缓存未命中关闭时仍可归属，而无需附带完整的元数据块。
func fillCloseIdentity(event *ConnectionCloseEvent, meta any) {
	type identityMeta interface {
		GetProcess() string
		GetUid() int64
	}
	switch m := meta.(type) {
	case *C.Metadata:
		if m == nil {
			return
		}
		event.ProcessName = m.Process
		if m.Uid != 0 {
			event.UID = int64(m.Uid)
		}
		// Android 下 Process 已被 FindPackageName 覆写为包名，回填 PackageName 供 pkg: 归因桶使用。
		if m.Process != "" {
			event.PackageName = m.Process
		}
	case map[string]any:
		if v, ok := m["packageName"].(string); ok {
			event.PackageName = v
		}
		if v, ok := m["process"].(string); ok {
			event.ProcessName = v
		}
		switch u := m["uid"].(type) {
		case float64:
			event.UID = int64(u)
		case int64:
			event.UID = u
		case int:
			event.UID = int64(u)
		}
	default:
		if im, ok := meta.(identityMeta); ok {
			event.ProcessName = im.GetProcess()
			if uid := im.GetUid(); uid != 0 {
				event.UID = uid
			}
		}
	}
}

// closeEventThrottler 在快速连接关闭事件跨越 JNI 之前将其合并。
// 历史背景（合批前）：大规模关闭（选择器切换、配置重载）叠加高变动流量可连续触发数百个 OnLeave 回调，
// 每一个都是一次 JNI 回调；Rust 端队列有界（1024），被填满后 join/close 回退为在 Go goroutine 上的同步 JNI 调用。
// 这叠加当时在 patchSelector 线程上同步执行的 closeConnByGroup（现已移至后台 goroutine），使节点选择看起来像是挂死了。
// 现在与 joinEventThrottler 对称：一批事件在 flush 时只触发一次回调、一次 JNI 推送 （tunnel.go 把整批打包为一个负载）。
type closeEventThrottler struct {
	mu       sync.Mutex
	pending  map[string]*ConnectionCloseEvent
	order    []string
	timer    *time.Timer
	listener func([]*ConnectionCloseEvent)
}

const (
	closeEventFlushInterval = 100 * time.Millisecond
	// 当合并批次足够大时，及早冲刷，因为继续等待已无意义。
	closeEventFlushBatch = 128
)

var leaveThrottler closeEventThrottler

func (t *closeEventThrottler) offer(event *ConnectionCloseEvent) {
	t.mu.Lock()
	if t.pending == nil {
		t.pending = make(map[string]*ConnectionCloseEvent, closeEventFlushBatch)
	}
	if _, exists := t.pending[event.ID]; !exists {
		t.order = append(t.order, event.ID)
	}
	t.pending[event.ID] = event
	shouldFlushNow := len(t.order) >= closeEventFlushBatch
	if shouldFlushNow {
		if t.timer != nil {
			t.timer.Stop()
			t.timer = nil
		}
	} else if t.timer == nil {
		t.timer = time.AfterFunc(closeEventFlushInterval, t.flush)
	}
	t.mu.Unlock()
	if shouldFlushNow {
		t.flush()
	}
}

func (t *closeEventThrottler) flush() {
	t.mu.Lock()
	t.timer = nil
	pending := t.pending
	order := t.order
	listener := t.listener
	t.pending = nil
	t.order = nil
	t.mu.Unlock()
	if listener == nil || len(order) == 0 {
		return
	}
	events := make([]*ConnectionCloseEvent, 0, len(order))
	for _, id := range order {
		if event, ok := pending[id]; ok {
			events = append(events, event)
		}
	}
	if len(events) != 0 {
		listener(events)
	}
}

func (t *closeEventThrottler) setListener(listener func([]*ConnectionCloseEvent)) {
	t.mu.Lock()
	t.listener = listener
	t.mu.Unlock()
}

// drain 立即冲刷任何缓冲事件（监听器拆卸/取消订阅）。
func (t *closeEventThrottler) drain() {
	t.mu.Lock()
	if t.timer != nil {
		t.timer.Stop()
		t.timer = nil
	}
	t.mu.Unlock()
	t.flush()
}

// joinEventThrottler 在连接建立事件跨越 JNI 之前将其合批，与 closeEventThrottler 对称。
// OnJoin 曾在 mihomo 的连接建立 goroutine 上逐事件执行 JSON 序列化并推送一次 JNI；
// UDP/DNS/QUIC 高周转场景的 join 洪峰同样能填满 Rust 端有界队列（1024），此后每个事件回退为同步 JNI 调用，直接拖慢连接建立路径。
// 合并为 100ms 窗口 / 128 条一批后，每批只做一次序列化和一次 JNI 推送。
type joinEventThrottler struct {
	mu       sync.Mutex
	pending  map[string]*ConnectionJoinEvent
	order    []string
	timer    *time.Timer
	listener func([]*ConnectionJoinEvent)
}

const (
	joinEventFlushInterval = 100 * time.Millisecond
	// 当合并批次足够大时，及早冲刷，因为继续等待已无意义。
	joinEventFlushBatch = 128
)

var joinThrottler joinEventThrottler

func (t *joinEventThrottler) offer(event *ConnectionJoinEvent) {
	t.mu.Lock()
	if t.pending == nil {
		t.pending = make(map[string]*ConnectionJoinEvent, joinEventFlushBatch)
	}
	if _, exists := t.pending[event.ID]; !exists {
		t.order = append(t.order, event.ID)
	}
	t.pending[event.ID] = event
	shouldFlushNow := len(t.order) >= joinEventFlushBatch
	if shouldFlushNow {
		if t.timer != nil {
			t.timer.Stop()
			t.timer = nil
		}
	} else if t.timer == nil {
		t.timer = time.AfterFunc(joinEventFlushInterval, t.flush)
	}
	t.mu.Unlock()
	if shouldFlushNow {
		t.flush()
	}
}

func (t *joinEventThrottler) flush() {
	t.mu.Lock()
	t.timer = nil
	pending := t.pending
	order := t.order
	listener := t.listener
	t.pending = nil
	t.order = nil
	t.mu.Unlock()
	if listener == nil || len(order) == 0 {
		return
	}
	events := make([]*ConnectionJoinEvent, 0, len(order))
	for _, id := range order {
		if event, ok := pending[id]; ok {
			events = append(events, event)
		}
	}
	if len(events) != 0 {
		listener(events)
	}
}

func (t *joinEventThrottler) setListener(listener func([]*ConnectionJoinEvent)) {
	t.mu.Lock()
	t.listener = listener
	t.mu.Unlock()
}

// discard 撤销仍在窗口内、尚未推送的 join（连接在窗口内就被关闭）。
// 若冲刷与关闭并发、close 先于 join 到达 App，由 App 侧 recently-closed 守卫兜底，保证乱序时不出现"幽灵连接"。
func (t *joinEventThrottler) discard(id string) {
	t.mu.Lock()
	if t.pending != nil {
		delete(t.pending, id)
	}
	t.mu.Unlock()
}

// drain 立即冲刷任何缓冲事件（监听器拆卸/取消订阅）。
func (t *joinEventThrottler) drain() {
	t.mu.Lock()
	if t.timer != nil {
		t.timer.Stop()
		t.timer = nil
	}
	t.mu.Unlock()
	t.flush()
}

// SetConnectionLeaveListener 注册一个在连接关闭时被调用的回调。
// 事件在跨越 JNI 边界之前会被合并（参见 closeEventThrottler），回调收到的是同一窗口内的事件切片。
func SetConnectionLeaveListener(listener func([]*ConnectionCloseEvent)) {
	if listener == nil {
		leaveThrottler.drain()
		leaveThrottler.setListener(nil)
		statistic.DefaultManager.OnLeave = nil
		return
	}
	leaveThrottler.setListener(listener)
	statistic.DefaultManager.OnLeave = func(info *statistic.TrackerInfo) {
		event := &ConnectionCloseEvent{
			ID:             info.UUID.String(),
			Upload:         info.UploadTotal.Load(),
			Download:       info.DownloadTotal.Load(),
			UploadDelta:    info.UploadTotal.Load() - info.InitialUpload,
			DownloadDelta:  info.DownloadTotal.Load() - info.InitialDownload,
			Rule:           info.Rule,
			RulePayload:    info.RulePayload,
			Chains:         info.Chain,
			ProviderChains: info.ProviderChain,
		}
		fillCloseIdentity(event, info.Metadata)
		// 若该连接的 join 仍滞留在合批窗口内（连接生命周期短于窗口），先撤销它，避免 close 先于 join 到达 App 造成幽灵连接。
		joinThrottler.discard(event.ID)
		leaveThrottler.offer(event)
	}
}

// ClearConnectionLeaveListener 会注销连接关闭回调。
func ClearConnectionLeaveListener() {
	leaveThrottler.drain()
	leaveThrottler.setListener(nil)
	statistic.DefaultManager.OnLeave = nil
}

// SetConnectionJoinListener 注册一个在连接建立时被调用的回调。
// 事件在跨越 JNI 边界之前会被合批（参见 joinEventThrottler），回调收到的是同一窗口内的事件切片。
func SetConnectionJoinListener(listener func([]*ConnectionJoinEvent)) {
	if listener == nil {
		joinThrottler.drain()
		joinThrottler.setListener(nil)
		statistic.DefaultManager.OnJoin = nil
		return
	}
	joinThrottler.setListener(listener)

	statistic.DefaultManager.OnJoin = func(info *statistic.TrackerInfo) {
		event := &ConnectionJoinEvent{
			ID:             info.UUID.String(),
			Start:          info.Start,
			Metadata:       info.Metadata,
			Rule:           info.Rule,
			RulePayload:    info.RulePayload,
			Chains:         info.Chain,
			ProviderChains: info.ProviderChain,
		}
		joinThrottler.offer(event)
	}
}

// ClearConnectionJoinListener unregisters the connection-join callback.
func ClearConnectionJoinListener() {
	joinThrottler.drain()
	joinThrottler.setListener(nil)
	statistic.DefaultManager.OnJoin = nil
}

// TrafficUpdateEvent contains periodic upload/download traffic statistics.
type TrafficUpdateEvent struct {
	UploadTotal   int64 `json:"uploadTotal"`
	DownloadTotal int64 `json:"downloadTotal"`
	UploadSpeed   int64 `json:"uploadSpeed"`
	DownloadSpeed int64 `json:"downloadSpeed"`
}

// SetTrafficUpdateListener registers a callback invoked on each traffic statistics tick.
func SetTrafficUpdateListener(listener func(*TrafficUpdateEvent)) {
	if listener == nil {
		statistic.DefaultManager.OnTrafficUpdate = nil
		return
	}

	statistic.DefaultManager.OnTrafficUpdate = func(uploadTotal, downloadTotal, uploadSpeed, downloadSpeed int64) {
		event := &TrafficUpdateEvent{
			UploadTotal:   uploadTotal,
			DownloadTotal: downloadTotal,
			UploadSpeed:   uploadSpeed,
			DownloadSpeed: downloadSpeed,
		}
		listener(event)
	}
}

// ClearTrafficUpdateListener unregisters the traffic-update callback.
func ClearTrafficUpdateListener() {
	statistic.DefaultManager.OnTrafficUpdate = nil
}

func closeMatch(filter func(conn C.Connection) bool) {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		if filter(c) {
			_ = c.Close()
		}
		return true
	})
}

func closeConnByGroup(name string) {
	closeMatch(func(conn C.Connection) bool {
		for _, c := range conn.Chains() {
			if c == name {
				return true
			}
		}

		return false
	})
}
