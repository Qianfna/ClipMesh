"""Build per-user NSIS installers from explicitly selected local payloads."""
from pathlib import Path
import hashlib,json,shutil,subprocess,sys
ROOT=Path(__file__).resolve().parents[1];QA=ROOT/'build/qa/windows-installer-064';PAYLOAD=QA/'payload'
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def compile_setup(version,payload,output,label):
 (payload/'setup-license.txt').write_text((payload/'LICENSE').read_text(encoding='utf-8-sig'),encoding='utf-16')
 files=sorted(p for p in payload.rglob('*') if p.is_file())
 assert files and not any(p.suffix.lower() in ['.pdb','.private','.keystore'] for p in files)
 delete=QA/(label+'-delete.nsh')
 lines=['Delete "$INSTDIR\\'+p.relative_to(payload).as_posix().replace('/','\\')+'"' for p in files]
 folders=sorted({p.parent.relative_to(payload).as_posix() for p in files if p.parent!=payload},key=lambda x:(x.count('/'),x),reverse=True)
 lines += ['RMDir "$INSTDIR\\'+d.replace('/','\\')+'"' for d in folders]
 delete.write_text('\n'.join(lines)+'\n',encoding='utf-8-sig')
 compiler=ROOT/'build/installer-tools/nsis-3.13/makensis.exe'
 command=[str(compiler),'/INPUTCHARSET','UTF8','/V2','/DAPP_VERSION='+version,'/DPAYLOAD_DIR='+str(payload),'/DOUTPUT_FILE='+str(output),'/DDELETE_INCLUDE='+str(delete),str(ROOT/'windows/installer/ClipMesh.nsi')]
 p=subprocess.run(command,cwd=ROOT,capture_output=True)
 if p.returncode:raise RuntimeError(p.stdout.decode('utf-8','replace')+p.stderr.decode('utf-8','replace'))
 report={'version':version,'payload':{p.relative_to(payload).as_posix():{'bytes':p.stat().st_size,'sha256':sha(p)} for p in files},'setup_sha256':sha(output),'setup_bytes':output.stat().st_size,'self_contained':(payload/'windows/coreclr.dll').is_file(),'uninstall_manifest_only':True}
 (QA/(label+'-build.json')).write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 return report
def main():
 QA.mkdir(parents=True,exist_ok=True)
 for name in ['LICENSE','PRIVACY.md','THIRD-PARTY-NOTICES.md']:shutil.copy2(ROOT/name,PAYLOAD/name)
 shutil.copytree(ROOT/'licenses',PAYLOAD/'licenses',dirs_exist_ok=True)
 (PAYLOAD/'relay').mkdir(exist_ok=True)
 relay=ROOT/'发布/v0.6.3/relay/clipmesh-relay.exe'
 if not relay.is_file():relay=ROOT/'build/qa/security-060/clipmesh-relay.exe'
 assert relay.is_file(),'Build the LAN relay using the README first'
 shutil.copy2(relay,PAYLOAD/'relay/clipmesh-relay.exe')
 (PAYLOAD/'工具').mkdir(exist_ok=True);shutil.copy2(ROOT/'工具/启用手机自动发送.ps1',PAYLOAD/'工具/启用手机自动发送.ps1')
 (PAYLOAD/'使用说明.txt').write_text('ClipMesh Windows 0.6.4\n作者：Qianfan\n仓库：Qianfna/ClipMesh\n\n本版本包含 .NET 运行时，无需另装。升级前请从系统托盘正常退出旧版。账号、配对和历史保存在独立的 %LOCALAPPDATA%\\ClipMesh 目录；卸载不删除它们。\n\n手机先与电脑接入同一局域网，在电脑点“连接手机”，手机查找并核对配对码。普通 Android 可用系统分享或前台发送；增强授权可选。云端需单独同意和登录。\n',encoding='utf-8-sig')
 assert (PAYLOAD/'windows/coreclr.dll').is_file() and (PAYLOAD/'windows/hostfxr.dll').is_file()
 setup=QA/'ClipMesh-0.6.4-Windows-x64-Setup.exe'
 current=compile_setup('0.6.4',PAYLOAD,setup,'current')
 # Use the actual preserved 0.6.3 desktop binaries for an upgrade fixture.
 if (ROOT/'发布/v0.6.3/windows').is_dir():
  old=QA/'previous-payload';shutil.copytree(ROOT/'发布/v0.6.3/windows',old/'windows',dirs_exist_ok=True)
  shutil.copytree(ROOT/'发布/v0.6.3/relay',old/'relay',dirs_exist_ok=True)
  for name in ['LICENSE','PRIVACY.md','THIRD-PARTY-NOTICES.md']:shutil.copy2(ROOT/name,old/name)
  compile_setup('0.6.3',old,QA/'ClipMesh-0.6.3-QA-Setup.exe','previous')
 print(json.dumps({'installer':str(setup),'bytes':current['setup_bytes'],'sha256':current['setup_sha256'],'payload_files':len(current['payload']),'self_contained':current['self_contained']},ensure_ascii=False))
if __name__=='__main__':main()
