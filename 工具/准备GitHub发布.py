"""Prepare reviewed public source and assets. No GitHub writes or credential access."""
from pathlib import Path
import hashlib,json,re,shutil,subprocess
ROOT=Path(__file__).resolve().parents[1];RECORD=ROOT/'记录/2026-11-29-GitHub-0.6.4与Windows安装包';QA=ROOT/'build/qa/windows-installer-064';PUBLIC=RECORD/'public-assets'
def load(p):return json.loads(p.read_text(encoding='utf-8-sig'))
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def git(*args):return subprocess.check_output(['git',*args],cwd=ROOT).decode('utf-8').strip()
def main():
 PUBLIC.mkdir(parents=True,exist_ok=True)
 android=load(ROOT/'发布/v0.6.4/验证.json');windows=load(QA/'installer-results.json');ui=load(QA/'setup-ui-results.json');build=load(QA/'current-build.json')
 setup=QA/'ClipMesh-0.6.4-Windows-x64-Setup.exe';apk=ROOT/'发布/v0.6.4/ClipMesh-0.6.4-android-preview.apk'
 assert all(windows['checks'].values()) and all(ui.values()) and windows['setup_sha256']==sha(setup)==build['setup_sha256']
 assert android['apk_sha256']==sha(apk) and all(android['lifecycle']['checks'].values()) and all(android['release_ui']['checks'].values())
 for line in (ROOT/'发布/v0.6.4/SHA256SUMS.txt').read_text(encoding='utf-8').splitlines():
  digest,name=line.split('  ',1);assert sha(ROOT/'发布/v0.6.4'/name)==digest
 public={'version':'0.6.4','date':'2026-11-29','author':'Qianfan','repository':'Qianfna/ClipMesh',
  'android':{'versionCode':20,'apk_sha256':sha(apk),'signer_sha256':android['apk_signer_sha256'],'same_signer_as_063':android['same_signer_as_063'],'jvm':android['android_jvm'],'lint':android['android_lint'],'lifecycle_checks':android['lifecycle']['checks'],'observations':android['lifecycle']['observations'],'release_ui_checks':android['release_ui']['checks'],'limits':android['limits'],'restricted_background_negative_case':{k:android['restricted_background_negative_case'][k] for k in ['observed_app_op','observed_system_events','observed_drop_durations_ms','service_stopped_after_about_seconds','passed_background_observation']},'scope':'SDK 37 synthetic AVD only; no physical-device identity or credentials included'},
  'windows':{'version':'0.6.4','architecture':'x64','self_contained':True,'included_dotnet':'8.0.32','setup_sha256':sha(setup),'setup_bytes':setup.stat().st_size,'payload_files':len(build['payload']),'installer_checks':windows['checks'],'setup_ui_checks':ui,'scope':windows['scope'],'code_signed':False},
  'privacy':'Public summary omits real device serials, account data, clipboard payloads, tokens, keys and local paths.'}
 (ROOT/'docs/validation/v0.6.4.json').write_text(json.dumps(public,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 sources={'ClipMesh-0.6.4-android-preview.apk':apk,'ClipMesh-0.6.4-Windows-x64-Setup.exe':setup,'LICENSE':ROOT/'LICENSE','PRIVACY.md':ROOT/'PRIVACY.md','THIRD-PARTY-NOTICES.md':ROOT/'THIRD-PARTY-NOTICES.md','ClipMesh-0.6.4-validation.json':ROOT/'docs/validation/v0.6.4.json'}
 for name,p in sources.items():shutil.copy2(p,PUBLIC/name)
 (PUBLIC/'SHA256SUMS.txt').write_text(''.join(sha(PUBLIC/name)+'  '+name+'\n' for name in sorted(sources)),encoding='utf-8')
 sources['SHA256SUMS.txt']=PUBLIC/'SHA256SUMS.txt'
 shutil.copy2(setup,ROOT/'发布/v0.6.4'/setup.name)
 (ROOT/'发布/v0.6.4/Windows安装包验证.json').write_text(json.dumps({'version':'0.6.4','build':{'setup_sha256':build['setup_sha256'],'setup_bytes':build['setup_bytes'],'self_contained':True,'payload_files':len(build['payload'])},'checks':windows,'ui':ui,'code_signed':False},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 tracked=[x for x in git('ls-files','-z').split('\0') if x]
 extra=[x for x in git('ls-files','--others','--exclude-standard','-z').split('\0') if x]
 allowed_tools={'工具/构建Windows安装包.py','工具/准备GitHub发布.py','工具/发布当前版本.py'}
 allowed=[]
 for name in extra:
  if name.startswith(('android/app/src/','windows/installer/','docs/')) or name in allowed_tools or name.startswith('tests/ui/verify-') and name.endswith(('.py','.ps1')):allowed.append(name)
 paths=sorted(set(tracked+allowed))
 patterns=[re.compile(rb'gh[pousr]_[A-Za-z0-9]{30,}'),re.compile(rb'github_pat_[A-Za-z0-9_]{30,}'),re.compile(rb'AKIA[0-9A-Z]{16}'),re.compile(rb'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----')]
 private_serial=load(ROOT/'记录/2026-11-29-可选保活与开机恢复/baseline.json')['physical_phone_serial'].encode()
 manifest={}
 for name in paths:
  p=ROOT/name
  assert p.is_file() and not p.is_symlink(),name
  assert not any(x in p.parts for x in ['__pycache__','build','记录','发布','.venv']),name
  assert p.suffix.lower() not in {'.private','.keystore','.jks','.pdb','.pyc','.sqlite3','.log'},name
  data=p.read_bytes()
  assert private_serial not in data,'Private device identity found in '+name
  assert not any(x.search(data) for x in patterns),'Potential credential found in '+name
  manifest[name]={'sha256':sha(p),'bytes':len(data)}
 result={'version':'0.6.4','repository':'Qianfna/ClipMesh','remote_base':git('rev-parse','origin/main'),'worktree':'build/qa/github-release-064/repo','files':manifest,'assets':{name:{'path':(PUBLIC/name).relative_to(ROOT).as_posix(),'sha256':sha(PUBLIC/name),'bytes':(PUBLIC/name).stat().st_size} for name in sources}}
 (RECORD/'upload-manifest.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 (RECORD/'pathspec.txt').write_bytes(b'\0'.join(x.encode('utf-8') for x in paths)+b'\0')
 print(json.dumps({'source_files':len(paths),'public_assets':len(sources),'installer_bytes':setup.stat().st_size,'private_material_scan':'passed'},ensure_ascii=False))
if __name__=='__main__':main()
