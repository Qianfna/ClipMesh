document.addEventListener("click", async (event) => {
  const copy = event.target.closest("[data-copy]");
  if (copy) {
    try { await navigator.clipboard.writeText(copy.dataset.copy); copy.textContent = "已复制"; }
    catch { copy.closest(".cm-code").querySelector("input").select(); copy.textContent = "请手动复制"; }
  }
  const confirmation = event.target.closest("[data-confirm]");
  if (confirmation && !window.confirm(confirmation.dataset.confirm)) event.preventDefault();
});
