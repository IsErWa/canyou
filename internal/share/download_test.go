package share

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"Canyou/internal/storage"
)

type downloadAPIResponse struct {
	OK        bool               `json:"ok"`
	Message   string             `json:"message"`
	Records   []storage.Download `json:"records"`
	Active    int                `json:"active"`
	Retention int                `json:"retention"`
}

const downloadTestDid = "abababababababab"

func downloadGet(t *testing.T, handler http.Handler, target string) *httptest.ResponseRecorder {
	t.Helper()
	request := httptest.NewRequest(http.MethodGet, target, nil)
	recorder := httptest.NewRecorder()
	handler.ServeHTTP(recorder, request)
	return recorder
}

func downloadPostAPI(t *testing.T, handler http.Handler, did string, body map[string]any) downloadAPIResponse {
	t.Helper()
	raw, _ := json.Marshal(body)
	request := httptest.NewRequest(http.MethodPost, "/api/downloads", strings.NewReader(string(raw)))
	request.Header.Set("Content-Type", "application/json")
	if did != "" {
		request.Header.Set("X-Device-ID", did)
	}
	recorder := httptest.NewRecorder()
	handler.ServeHTTP(recorder, request)
	var result downloadAPIResponse
	if err := json.Unmarshal(recorder.Body.Bytes(), &result); err != nil {
		t.Fatalf("解析下载接口响应失败: %v (%s)", err, recorder.Body.String())
	}
	return result
}

func TestDownloadRecorderTracksAndLists(t *testing.T) {
	t.Setenv("LOCALAPPDATA", t.TempDir())
	t.Cleanup(storage.CloseAll)
	root := zipTestRoot(t)
	handler := NewHandler(root, "", func() bool { return false }, "dev", nil, nil)

	if rec := downloadGet(t, handler, "/a.txt?did="+downloadTestDid+"&cy=download"); rec.Code != http.StatusOK {
		t.Fatalf("单文件下载应成功: %d", rec.Code)
	}
	if rec := downloadGet(t, handler, "/a.txt?did="+downloadTestDid+"&cy=preview"); rec.Code != http.StatusOK {
		t.Fatalf("预览打开应成功: %d", rec.Code)
	}
	// 打包下载：did 拼在 URL 查询里（POST 表单带不了 header）
	form := url.Values{"base": {"/"}}
	form.Add("paths", "/a.txt")
	form.Add("paths", "/sub")
	zipReq := httptest.NewRequest(http.MethodPost, "/zip?did="+downloadTestDid, strings.NewReader(form.Encode()))
	zipReq.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	if rec := httptest.NewRecorder(); func() bool { handler.ServeHTTP(rec, zipReq); return rec.Code == http.StatusOK }() == false {
		t.Fatal("打包下载应成功")
	}

	result := downloadPostAPI(t, handler, downloadTestDid, map[string]any{})
	if !result.OK {
		t.Fatalf("接口应返回成功: %+v", result)
	}
	if len(result.Records) != 3 {
		t.Fatalf("应记录 3 条（下载/预览/打包）: %+v", result.Records)
	}
	if result.Active != 0 {
		t.Fatalf("请求均已结束，在途应为 0: %d", result.Active)
	}
	byKind := map[string]storage.Download{}
	for _, r := range result.Records {
		byKind[r.Kind] = r
	}
	file, ok := byKind["file"]
	if !ok || file.Name != "a.txt" || file.Count != 1 || file.Bytes <= 0 {
		t.Fatalf("单文件记录异常: %+v", byKind)
	}
	if file.Total <= 0 {
		t.Fatalf("单文件应捕获声明大小: %+v", file)
	}
	if _, ok := byKind["preview"]; !ok {
		t.Fatalf("缺少预览记录: %+v", result.Records)
	}
	zip, ok := byKind["zip"]
	if !ok || zip.Count != 2 || len(zip.Files) == 0 || zip.Bytes <= 0 {
		t.Fatalf("打包记录异常: %+v", byKind)
	}

	// 其它设备看不到本机记录
	if other := downloadPostAPI(t, handler, "cdcdcdcdcdcdcdcd", map[string]any{}); len(other.Records) != 0 {
		t.Fatalf("设备隔离失败: %+v", other.Records)
	}
	// 缺少合法设备标识应被拒绝
	if bad := downloadPostAPI(t, handler, "", map[string]any{}); bad.OK {
		t.Fatal("无设备标识不应返回记录")
	}
	// 选择性删除：删除单文件记录后只剩打包与预览两条，且该条不再回灌
	if del := downloadPostAPI(t, handler, downloadTestDid, map[string]any{"action": "delete", "ids": []int64{file.ID}}); !del.OK || len(del.Records) != 2 {
		t.Fatalf("删除单条后应剩 2 条: %+v", del)
	} else {
		for _, r := range del.Records {
			if r.ID == file.ID {
				t.Fatalf("已删除记录仍回灌: %+v", r)
			}
		}
	}
	// 清空后归零，保留条数设置保留
	if err := downloadPostAPI(t, handler, downloadTestDid, map[string]any{"action": "retention", "limit": 50}); !err.OK || err.Retention != 50 {
		t.Fatalf("设置保留条数失败: %+v", err)
	}
	cleared := downloadPostAPI(t, handler, downloadTestDid, map[string]any{"action": "clear"})
	if !cleared.OK || len(cleared.Records) != 0 || cleared.Retention != 50 {
		t.Fatalf("清空后状态异常: %+v", cleared)
	}
}

func TestDownloadRecorderIgnoresUnidentified(t *testing.T) {
	t.Setenv("LOCALAPPDATA", t.TempDir())
	t.Cleanup(storage.CloseAll)
	root := zipTestRoot(t)
	handler := NewHandler(root, "", func() bool { return false }, "dev", nil, nil)
	// 无 did 的下载不落库
	if rec := downloadGet(t, handler, "/a.txt"); rec.Code != http.StatusOK {
		t.Fatalf("匿名下载仍应成功返回文件: %d", rec.Code)
	}
	if res := downloadPostAPI(t, handler, downloadTestDid, map[string]any{}); !res.OK || len(res.Records) != 0 {
		t.Fatalf("匿名下载不应记账: %+v", res.Records)
	}
}
