(async () => {
  const token = window.location.hash.slice(1) || sessionStorage.getItem("clipmesh_admin_setup_once") || "";
  history.replaceState(null, "", window.location.pathname);
  const field = document.getElementById("setup-token");
  const form = document.getElementById("setup-form");
  if (!/^[A-Za-z0-9_-]{43}$/.test(token)) {
    document.getElementById("setup-hint").hidden = false;
    form.querySelector("button").disabled = true;
    sessionStorage.removeItem("clipmesh_admin_setup_once");
    return;
  }
  field.value = token;
  sessionStorage.setItem("clipmesh_admin_setup_once", token);
  const username = form.querySelector('[name="username"]');
  if (!username.value) {
    const button = form.querySelector("button");
    button.disabled = true;
    try {
      const body = new URLSearchParams({ action: "inspect", token, csrfmiddlewaretoken: form.querySelector('[name="csrfmiddlewaretoken"]').value });
      const response = await fetch(window.location.pathname, { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/x-www-form-urlencoded" }, body });
      if (!response.ok || !(response.headers.get("content-type") || "").includes("application/json")) throw new Error();
      const value = await response.json();
      username.value = value.username;
      button.disabled = false;
    } catch {
      const hint = document.getElementById("setup-hint");
      hint.textContent = "设置入口无效或已过期，请重新双击本机的设置入口。";
      hint.hidden = false;
    }
  }
  form.addEventListener("submit", () => { sessionStorage.setItem("clipmesh_admin_setup_once", token); });
})();
