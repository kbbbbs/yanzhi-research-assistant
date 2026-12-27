let token = sessionStorage.getItem("research-token") || "";
let context = 0;

export const getToken = () => token;
export function invalidateRequests() {
  // A token can be reissued with the same value. Project A → B → A also
  // needs a fresh epoch even when no authentication change took place.
  ++context;
}
export function setToken(value) {
  invalidateRequests();
  token = value || "";
  if (token) sessionStorage.setItem("research-token", token);
  else sessionStorage.removeItem("research-token");
}

export class ApiError extends Error {
  constructor(message, status, code, invalidItems) {
    super(message);
    this.status = status;
    this.code = code;
    this.invalidItems = Array.isArray(invalidItems) ? invalidItems : [];
  }
}

function ensureCurrent(started) {
  if (started !== context)
    throw new ApiError("项目或登录状态已改变。", null, "STALE_CONTEXT");
}

async function send(path, options, blob) {
  const login = path === "/auth/login";
  if (!login && !token)
    throw new ApiError("请重新登录。", 401, "AUTH_REQUIRED");
  const started = context;
  const headers = new Headers(options.headers || {});
  if (!login) headers.set("Authorization", `Bearer ${token}`);
  let body = options.body;
  if (body && !(body instanceof FormData) && typeof body !== "string") {
    headers.set("Content-Type", "application/json");
    body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(`/api/research${path}`, {
      ...options,
      headers,
      body,
    });
  } catch {
    ensureCurrent(started);
    throw new ApiError(
      "服务暂时无法连接，请检查科研后端是否已启动。",
      0,
      "NETWORK",
    );
  }
  ensureCurrent(started);
  if (!login && response.status === 401) {
    setToken("");
    window.dispatchEvent(new Event("research-unauthorized"));
    throw new ApiError("登录已失效，请重新登录。", 401, "AUTH_REQUIRED");
  }
  const type = response.headers.get("content-type") || "";
  let data;
  try {
    data =
      blob && response.ok
        ? await response.blob()
        : type.includes("json")
          ? await response.json()
          : await response.text();
  } finally {
    ensureCurrent(started);
  }
  if (!response.ok)
    throw new ApiError(
      data?.message ||
        data?.msg ||
        (blob
          ? "文件暂时无法读取，请核对访问权限与文件状态。"
          : `请求失败（${response.status}）`),
      response.status,
      data?.code,
      data?.invalidItems,
    );
  return data;
}

export async function streamRequest(path, signal, consume, lastEventId) {
  const started = context;
  if (!token) throw new ApiError("请重新登录。", 401, "AUTH_REQUIRED");
  const res = await fetch(`/api/research${path}`, {
    headers: { Authorization: `Bearer ${token}`, Accept: "text/event-stream",
      ...(Number.isSafeInteger(lastEventId) && lastEventId >= 0 ? { "Last-Event-ID": String(lastEventId) } : {}),
    },
    cache: "no-store", signal,
  });
  ensureCurrent(started);
  if (res.status === 401) {
    setToken("");
    window.dispatchEvent(new Event("research-unauthorized"));
  }
  if (!res.ok || !res.body || !res.headers.get("content-type")?.includes("text/event-stream")) {
    await res.body?.cancel().catch(() => {});
    throw new ApiError("增量通道暂时不可用。", res.status, "STREAM_UNAVAILABLE");
  }
  return consume(res.body, () => ensureCurrent(started));
}

export function request(path, options = {}) {
  return send(path, options, false);
}

export function authorizedBlob(path) {
  return send(path, {}, true);
}

export async function download(path, name) {
  const blob = await authorizedBlob(path);
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = name || "research-output";
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export function downloadText(text, name, type = "text/plain;charset=utf-8") {
  const url = URL.createObjectURL(new Blob([text], { type }));
  const link = document.createElement("a");
  link.href = url;
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
