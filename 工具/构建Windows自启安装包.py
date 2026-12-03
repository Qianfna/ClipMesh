"""Package the local Windows 0.6.5 startup build without replacing previous releases."""
from pathlib import Path
import hashlib
import importlib.util
import json
import shutil

ROOT = Path(__file__).resolve().parents[1]
VERSION = "0.6.5"
RELEASE = ROOT / "发布" / ("v" + VERSION)
QA = ROOT / "build/qa/windows-startup-065"
PAYLOAD = QA / "payload"

def main():
    assert (RELEASE / "windows/coreclr.dll").is_file(), "Publish the self-contained win-x64 desktop first"
    PAYLOAD.mkdir(parents=True, exist_ok=True)
    shutil.copytree(RELEASE / "windows", PAYLOAD / "windows", dirs_exist_ok=True)
    for name in ["LICENSE", "PRIVACY.md", "THIRD-PARTY-NOTICES.md"]:
        shutil.copy2(ROOT / name, PAYLOAD / name)
    shutil.copytree(ROOT / "licenses", PAYLOAD / "licenses", dirs_exist_ok=True)
    (PAYLOAD / "relay").mkdir(exist_ok=True)
    relay = ROOT / "发布/v0.6.3/relay/clipmesh-relay.exe"
    if not relay.is_file(): relay = ROOT / "build/qa/security-060/clipmesh-relay.exe"
    assert relay.is_file(), "Build the LAN relay using the README first"
    shutil.copy2(relay, PAYLOAD / "relay/clipmesh-relay.exe")
    (PAYLOAD / "工具").mkdir(exist_ok=True)
    shutil.copy2(ROOT / "工具/启用手机自动发送.ps1", PAYLOAD / "工具/启用手机自动发送.ps1")
    instructions = r"""ClipMesh Windows 0.6.5 本地构建
作者：Qianfan

新增：设置 → 同步与后台 → 开机自启，默认关闭。
勾选后登录 Windows 自动在系统托盘运行；取消勾选即关闭。
双击托盘图标可以打开窗口；退出后要等下次登录才自动启动。
当前用户生效，无需管理员权限。若被 Windows 禁用，请检查系统的启动应用设置。
首次使用仍需自行阅读并同意隐私告知。便携版移动目录后需重新开启自启。

本包包含 .NET 运行时，无需另装。安装包为 ClipMesh-0.6.5-Windows-x64-Setup.exe。
升级前请从系统托盘正常退出旧版；账号、配对和历史保留在独立的 %LOCALAPPDATA%\ClipMesh。
卸载移除指向本安装目录的自启项，保留账号、配对及历史，不改动其他路径的自启项。
不想安装时可运行本目录“启动ClipMesh.cmd”；建议固定目录后再启用自启。

验证：自启专项与原生 WPF 界面检查通过；未实际重启本机验证。
"""
    (PAYLOAD / "使用说明.txt").write_text(instructions, encoding="utf-8-sig")
    spec = importlib.util.spec_from_file_location("clipmesh_installer", ROOT / "工具/构建Windows安装包.py")
    builder = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(builder)
    builder.QA = QA
    setup = QA / ("ClipMesh-" + VERSION + "-Windows-x64-Setup.exe")
    report = builder.compile_setup(VERSION, PAYLOAD, setup, "startup")
    for name in ["relay", "工具", "licenses"]:
        shutil.copytree(PAYLOAD / name, RELEASE / name, dirs_exist_ok=True)
    for name in ["LICENSE", "PRIVACY.md", "THIRD-PARTY-NOTICES.md", "使用说明.txt"]:
        shutil.copy2(PAYLOAD / name, RELEASE / name)
    shutil.copy2(setup, RELEASE / setup.name)
    launcher = '@echo off\nchcp 65001 >nul\nstart "" /D "%~dp0windows" "%~dp0windows\\ClipMesh.Windows.exe" %*\n'
    (RELEASE / "启动ClipMesh.cmd").write_bytes(launcher.replace("\n", "\r\n").encode("utf-8"))
    (RELEASE / "开始这里.md").write_text(instructions, encoding="utf-8-sig")
    (RELEASE / "SHA256SUMS.txt").write_text(report["setup_sha256"] + "  " + setup.name + "\n", encoding="utf-8")
    print(json.dumps({"installer": str(RELEASE / setup.name), "bytes": report["setup_bytes"], "sha256": report["setup_sha256"], "self_contained": report["self_contained"]}, ensure_ascii=False))

if __name__ == "__main__":
    main()
