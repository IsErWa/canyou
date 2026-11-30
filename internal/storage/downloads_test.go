package storage

import (
	"testing"
	"time"
)

func dlTime(base time.Time, offset time.Duration) string {
	return base.Add(offset).Format(time.RFC3339Nano)
}

func TestDownloadAppendLoadAndIsolation(t *testing.T) {
	t.Setenv("LOCALAPPDATA", t.TempDir())
	t.Cleanup(CloseAll)
	const did = "abababababababab"
	base := time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC)

	if _, err := AppendDownload("", Download{Kind: "file", Name: "x"}); err == nil {
		t.Fatal("空设备指纹应被拒绝")
	}
	if _, err := AppendDownload(did, Download{Kind: "unknown", Name: "x"}); err == nil {
		t.Fatal("非法分类应被拒绝")
	}

	file, err := AppendDownload(did, Download{Kind: "file", Name: "a.txt", Files: []DownloadFile{{Name: "a.txt", Size: 100}}, Count: 1, Total: 100, Bytes: 100, Started: dlTime(base, 0), Ended: dlTime(base, time.Second), Status: "done"})
	if err != nil || file.ID != 1 {
		t.Fatalf("首条记录: %+v err=%v", file, err)
	}
	if _, err = AppendDownload(did, Download{Kind: "zip", Name: "Canyou-20260101-100100.zip (打包 3 项)", Files: []DownloadFile{{Name: "a"}, {Name: "b"}, {Name: "c"}}, Count: 3, Total: 300, Bytes: 300, Started: dlTime(base, time.Minute), Ended: dlTime(base, 2*time.Minute), Status: "done"}); err != nil {
		t.Fatal(err)
	}
	// 其它设备看不到本机记录
	if other, err := LoadDownloads("cdcdcdcdcdcdcdcd", 0); err != nil || len(other) != 0 {
		t.Fatalf("设备隔离失败: %+v err=%v", other, err)
	}

	records, err := LoadDownloads(did, 0)
	if err != nil || len(records) != 2 {
		t.Fatalf("应有 2 条记录: %d err=%v", len(records), err)
	}
	if records[0].Kind != "zip" || records[1].Kind != "file" { // 倒序：最新在前
		t.Fatalf("记录顺序应为倒序: %+v", records)
	}
	if records[1].Total != 100 || records[1].Count != 1 {
		t.Fatalf("字段丢失: %+v", records[1])
	}
}

func TestDownloadPreviewMergeAndRetention(t *testing.T) {
	t.Setenv("LOCALAPPDATA", t.TempDir())
	t.Cleanup(CloseAll)
	const did = "abababababababab"
	base := time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC)

	if _, err := AppendDownload(did, Download{Kind: "preview", Name: "movie.mp4", Count: 1, Total: 1 << 20, Bytes: 1 << 20, Started: dlTime(base, 0), Ended: dlTime(base, time.Second), Status: "done"}); err != nil {
		t.Fatal(err)
	}
	// 同文件、窗口内的二次预览应并入上一条，计数累加而非新增
	if _, err := AppendDownload(did, Download{Kind: "preview", Name: "movie.mp4", Total: 1 << 20, Bytes: 512 << 10, Started: dlTime(base, time.Minute), Ended: dlTime(base, 2*time.Minute), Status: "done"}); err != nil {
		t.Fatal(err)
	}
	records, err := LoadDownloads(did, 0)
	if err != nil || len(records) != 1 {
		t.Fatalf("窗口内预览应合并为一条: %d err=%v", len(records), err)
	}
	if records[0].Count != 2 || records[0].Bytes != (1<<20 + 512<<10) {
		t.Fatalf("合并未累加访问次数与字节: %+v", records[0])
	}
	// 超出合并窗口的预览另起一条
	if _, err := AppendDownload(did, Download{Kind: "preview", Name: "movie.mp4", Bytes: 1 << 20, Started: dlTime(base, 30*time.Minute), Ended: dlTime(base, 31*time.Minute), Status: "done"}); err != nil {
		t.Fatal(err)
	}
	if records, _ = LoadDownloads(did, 0); len(records) != 2 {
		t.Fatalf("超窗口预览应新起一条: %d", len(records))
	}

	// 保留条数：裁剪到 1 条后只剩最新，且设置持久化
	if err := SetDownloadRetention(did, 1); err != nil {
		t.Fatal(err)
	}
	records, err = LoadDownloads(did, 0)
	if err != nil || len(records) != 1 {
		t.Fatalf("保留上限应为 1: %d err=%v", len(records), err)
	}
	if limit, err := GetDownloadRetention(did); err != nil || limit != 1 {
		t.Fatalf("保留条数读取失败: %d err=%v", limit, err)
	}
	for _, bad := range []int{-1, dlMaxRetention + 1} {
		if err := SetDownloadRetention(did, bad); err == nil {
			t.Fatalf("接受了非法保留条数 %d", bad)
		}
	}

	// 清空记录但保留条数设置
	removed, err := ClearDownloads(did)
	if err != nil || removed != 1 {
		t.Fatalf("清空返回: %d err=%v", removed, err)
	}
	if records, _ := LoadDownloads(did, 0); len(records) != 0 {
		t.Fatalf("清空后仍有记录: %d", len(records))
	}
	if limit, _ := GetDownloadRetention(did); limit != 1 {
		t.Fatalf("清空不应改动保留条数: %d", limit)
	}
}

func TestDownloadStartFinishLifecycle(t *testing.T) {
	t.Setenv("LOCALAPPDATA", t.TempDir())
	t.Cleanup(CloseAll)
	const did = "abababababababab"
	base := time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC)

	// Begin → running 记录可见，Ended 空、Bytes 0
	started, err := StartDownload(did, Download{Kind: "zip", Name: "Canyou-20260101-100000.zip (打包 2 项)", Files: []DownloadFile{{Name: "a.txt", Size: 10}, {Name: "b.txt", Size: 20}}, Count: 2, Started: dlTime(base, 0)})
	if err != nil || started.ID != 1 || started.Status != "running" || started.Ended != "" {
		t.Fatalf("启动记录异常: %+v err=%v", started, err)
	}
	records, _ := LoadDownloads(did, 0)
	if len(records) != 1 || records[0].Status != "running" || len(records[0].Files) != 2 {
		t.Fatalf("running 记录应可见: %+v", records)
	}
	// Complete → done，附带结束时间与字节
	if err := FinishDownload(did, started.ID, dlTime(base, 3*time.Second), 42, 42, "done"); err != nil {
		t.Fatal(err)
	}
	records, _ = LoadDownloads(did, 0)
	if len(records) != 1 || records[0].Status != "done" || records[0].Bytes != 42 || records[0].Ended == "" {
		t.Fatalf("收尾未落库: %+v", records[0])
	}
	// 不存在的 ID 静默忽略
	if err := FinishDownload(did, 9999, dlTime(base, time.Second), 1, 1, "done"); err != nil {
		t.Fatalf("未知 ID 应无副作用: %v", err)
	}
	// 中断的预览不与历史合并
	if s, err := StartDownload(did, Download{Kind: "preview", Name: "v.mp4", Files: []DownloadFile{{Name: "v.mp4", Size: 100}}, Count: 1, Started: dlTime(base, 4*time.Second)}); err != nil {
		t.Fatal(err)
	} else if err := FinishDownload(did, s.ID, dlTime(base, 5*time.Second), 50, 0, "aborted"); err != nil {
		t.Fatal(err)
	}
	if s2, err := StartDownload(did, Download{Kind: "preview", Name: "v.mp4", Files: []DownloadFile{{Name: "v.mp4", Size: 100}}, Count: 1, Started: dlTime(base, 9*time.Second)}); err != nil {
		t.Fatal(err)
	} else if err := FinishDownload(did, s2.ID, dlTime(base, 10*time.Second), 80, 0, "aborted"); err != nil {
		t.Fatal(err)
	}
	records, _ = LoadDownloads(did, 0)
	if len(records) != 3 {
		t.Fatalf("中断预览不应合并: %d", len(records))
	}
	// 完成的预览在合并窗口内会并入最近一条已完成预览
	if s3, err := StartDownload(did, Download{Kind: "preview", Name: "m.mp4", Files: []DownloadFile{{Name: "m.mp4", Size: 1 << 20}}, Count: 1, Started: dlTime(base, 19*time.Second)}); err != nil {
		t.Fatal(err)
	} else if err := FinishDownload(did, s3.ID, dlTime(base, 20*time.Second), 1<<20, 1<<20, "done"); err != nil {
		t.Fatal(err)
	}
	before := len(mustLoad(t, did))
	if s4, err := StartDownload(did, Download{Kind: "preview", Name: "m.mp4", Files: []DownloadFile{{Name: "m.mp4", Size: 1 << 20}}, Count: 1, Started: dlTime(base, 24*time.Second)}); err != nil {
		t.Fatal(err)
	} else if err := FinishDownload(did, s4.ID, dlTime(base, 25*time.Second), 512<<10, 1<<20, "done"); err != nil {
		t.Fatal(err)
	}
	after := mustLoad(t, did)
	if len(after) != before {
		t.Fatalf("已完成预览应合并进历史条目并删除当前 running 记录: before=%d after=%d", before, len(after))
	}
	for _, r := range after {
		if r.Name == "m.mp4" && (r.Count != 2 || r.Bytes != (1<<20 + 512<<10)) {
			t.Fatalf("合并字节或次数错误: %+v", r)
		}
	}
}

func TestDownloadSelectiveDelete(t *testing.T) {
	t.Setenv("LOCALAPPDATA", t.TempDir())
	t.Cleanup(CloseAll)
	const did = "abababababababab"
	base := time.Date(2026, 1, 1, 10, 0, 0, 0, time.UTC)

	a, _ := AppendDownload(did, Download{Kind: "file", Name: "a.txt", Count: 1, Total: 10, Bytes: 10, Started: dlTime(base, 0), Ended: dlTime(base, time.Second), Status: "done"})
	b, _ := AppendDownload(did, Download{Kind: "zip", Name: "pack.zip", Files: []DownloadFile{{Name: "x"}}, Count: 1, Total: 20, Bytes: 20, Started: dlTime(base, time.Minute), Ended: dlTime(base, 2*time.Minute), Status: "aborted"})
	running, _ := StartDownload(did, Download{Kind: "file", Name: "big.bin", Count: 1, Started: dlTime(base, 3*time.Minute)})

	// 空 ids / 空设备应无副作用
	if n, err := DeleteDownloads(did, nil); err != nil || n != 0 {
		t.Fatalf("空删除应无操作: %d err=%v", n, err)
	}
	// 选择性删除已完成与中断记录，进行中的 running 记录应被跳过
	removed, err := DeleteDownloads(did, []int64{a.ID, b.ID, running.ID, 9999})
	if err != nil || removed != 2 {
		t.Fatalf("应删除 2 条（跳过 running 与不存在的 id）: %d err=%v", removed, err)
	}
	records := mustLoad(t, did)
	if len(records) != 1 || records[0].ID != running.ID || records[0].Status != "running" {
		t.Fatalf("进行中的记录不应被删除: %+v", records)
	}
	// 收尾后可再删除
	if err := FinishDownload(did, running.ID, dlTime(base, 4*time.Minute), 100, 100, "done"); err != nil {
		t.Fatal(err)
	}
	if removed, err := DeleteDownloads(did, []int64{running.ID}); err != nil || removed != 1 {
		t.Fatalf("完成后可删除: %d err=%v", removed, err)
	}
	if records = mustLoad(t, did); len(records) != 0 {
		t.Fatalf("全部删除后仍有记录: %+v", records)
	}
}

func mustLoad(t *testing.T, did string) []Download {
	t.Helper()
	records, err := LoadDownloads(did, 0)
	if err != nil {
		t.Fatal(err)
	}
	return records
}
