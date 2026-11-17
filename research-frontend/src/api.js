let token = sessionStorage.getItem("research-token") || "";
export const getToken = () => token;
export function setToken(value) {
  token = value || "";
  if (token) sessionStorage.setItem("research-token", token);
  else sessionStorage.removeItem("research-token");
}

export class ApiError extends Error {
  constructor(message, status, code) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export async function request(path, options = {}) {
  const headers = new Headers(options.headers || {});
  if (token) headers.set("Authorization", `Bearer ${token}`);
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
    throw new ApiError(
      "服务暂时无法连接，请检查科研后端是否已启动。",
      0,
      "NETWORK",
    );
  }
  const type = response.headers.get("content-type") || "";
  const data = type.includes("json")
    ? await response.json()
    : await response.text();
  if (!response.ok) {
    if (response.status === 401)
      window.dispatchEvent(new Event("research-unauthorized"));
    throw new ApiError(
      data?.message || data?.msg || `请求失败（${response.status}）`,
      response.status,
      data?.code,
    );
  }
  return data;
}

export async function authorizedBlob(path) {
  const response = await fetch(`/api/research${path}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!response.ok)
    throw new ApiError(
      "文件暂时无法读取，请核对访问权限与文件状态。",
      response.status,
    );
  return response.blob();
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
