"""Review/stage the allowlisted snapshot, then publish only with --publish."""
from pathlib import Path
import argparse,hashlib,json,os,shutil,subprocess,time,urllib.request,urllib.error,urllib.parse
ROOT=Path(__file__).resolve().parents[1];RECORD=ROOT/'记录/2026-11-29-GitHub-0.6.4与Windows安装包';REPO='Qianfna/ClipMesh';TAG='v0.6.4'
ENV={**os.environ,'GIT_TERMINAL_PROMPT':'0','GCM_INTERACTIVE':'Never'}
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def run(cwd,*args,check=True):
 p=subprocess.run(['git',*args],cwd=cwd,env=ENV,capture_output=True)
 if check and p.returncode:raise RuntimeError('Git '+args[0]+' failed: '+p.stderr.decode('utf-8','replace')[-1000:])
 return p.stdout.decode('utf-8','replace').strip()
def main():
 ap=argparse.ArgumentParser();ap.add_argument('--publish',action='store_true');args=ap.parse_args()
 manifest=json.loads((RECORD/'upload-manifest.json').read_text(encoding='utf-8'))
 tree_root=ROOT/manifest['worktree'];receipt_path=RECORD/'github-publication.json'
 receipt=json.loads(receipt_path.read_text(encoding='utf-8')) if receipt_path.exists() else {}
 def save():receipt_path.write_text(json.dumps(receipt,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 for name,row in manifest['files'].items():assert sha(ROOT/name)==row['sha256'],name
 for name,row in manifest['assets'].items():assert sha(ROOT/row['path'])==row['sha256'],name
 # The credential helper is read in memory only. Never print/store its response.
 p=subprocess.run(['git','credential','fill'],input='protocol=https\nhost=github.com\n\n',cwd=ROOT,text=True,capture_output=True,env=ENV)
 fields=dict(s.split('=',1) for s in p.stdout.splitlines() if '=' in s)
 token=fields.get('password') or os.getenv('GH_TOKEN') or os.getenv('GITHUB_TOKEN')
 if not token:raise RuntimeError('GitHub authentication unavailable')
 def api(path,method='GET',body=None,kind='application/json'):
  url=path if path.startswith('https://') else 'https://api.github.com'+path
  assert urllib.parse.urlparse(url).hostname in {'api.github.com','uploads.github.com'}
  raw=body if isinstance(body,bytes) else json.dumps(body,ensure_ascii=False).encode() if body is not None else None
  req=urllib.request.Request(url,data=raw,method=method,headers={'Authorization':'Bearer '+token,'Accept':'application/vnd.github+json','X-GitHub-Api-Version':'2022-11-28','User-Agent':'ClipMesh-release','Content-Type':kind})
  try:
   with urllib.request.urlopen(req,timeout=240) as res:return json.load(res)
  except urllib.error.HTTPError as e:raise RuntimeError('GitHub API '+method+' failed with HTTP '+str(e.code)) from None
 account=api('/user');assert account['login']=='Qianfna'
 repo=api('/repos/'+REPO);assert repo['full_name']==REPO and not repo['private'] and repo['permissions']['push']
 if not receipt.get('commit'):
  assert run(tree_root,'rev-parse','HEAD')==manifest['remote_base']
  for name in manifest['files']:
   dest=tree_root/name;dest.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(ROOT/name,dest)
  run(tree_root,'add','--pathspec-from-file='+str(RECORD/'pathspec.txt'),'--pathspec-file-nul')
  run(tree_root,'-c','core.whitespace=-blank-at-eof','diff','--cached','--check')
  staged=set(run(tree_root,'diff','--cached','--name-only','-z').split('\0'))-{''}
  assert staged and staged<=set(manifest['files'])
  run(tree_root,'-c','user.name=Qianfan','-c','user.email='+str(account['id'])+'+Qianfna@users.noreply.github.com','commit','-m','Release ClipMesh 0.6.4 with optional Android recovery and Windows installer')
  receipt.update(repository=repo['html_url'],base_commit=manifest['remote_base'],commit=run(tree_root,'rev-parse','HEAD'),staged_files=len(staged),source_files=len(manifest['files']),assets=[]);save()
 head=receipt['commit'];assert run(tree_root,'rev-parse','HEAD')==head
 if not args.publish:
  print(json.dumps({'review_ready':True,'commit':head,'source_files':len(manifest['files']),'staged_files':receipt['staged_files'],'assets':list(manifest['assets'])}));return
 current=api('/repos/'+REPO+'/git/ref/heads/main')['object']['sha']
 if current!=head:
  assert current==manifest['remote_base'],'Remote advanced; preserve it and review again'
  local_tag=run(tree_root,'rev-parse','--verify','refs/tags/'+TAG,check=False)
  if not local_tag:run(tree_root,'tag',TAG,head)
  else:assert local_tag==head
  run(tree_root,'push','--atomic','origin','HEAD:refs/heads/main','refs/tags/'+TAG)
 assert api('/repos/'+REPO+'/git/ref/heads/main')['object']['sha']==head
 assert api('/repos/'+REPO+'/git/ref/tags/'+TAG)['object']['sha']==head
 remote_tree=api('/repos/'+REPO+'/git/trees/'+head+'?recursive=1');assert not remote_tree.get('truncated')
 remote={x['path']:x['sha'] for x in remote_tree['tree'] if x['type']=='blob'}
 for name in manifest['files']:
  expected=run(tree_root,'rev-parse',head+':'+name);assert remote.get(name)==expected,name
 receipt.update(source_published=True,source_tree_verified=True,source_tree=remote_tree['sha']);save();print('Verified source commit '+head,flush=True)
 if not receipt.get('release_id'):
  existing=api('/repos/'+REPO+'/releases?per_page=50')
  assert not any(x['tag_name']==TAG for x in existing),'Existing release without matching receipt; refusing overwrite'
  notes=(RECORD/'release-notes.md').read_text(encoding='utf-8')
  obj=api('/repos/'+REPO+'/releases','POST',{'tag_name':TAG,'target_commitish':head,'name':'ClipMesh v0.6.4（Windows 安装程序 / Android 预览版）','body':notes,'draft':True,'prerelease':True})
  receipt['release_id']=obj['id'];save()
 obj=api('/repos/'+REPO+'/releases/'+str(receipt['release_id']))
 existing={x['name']:x for x in obj['assets']}
 for name,row in manifest['assets'].items():
  asset=existing.get(name)
  if asset is None:
   asset=api(obj['upload_url'].split('{')[0]+'?name='+urllib.parse.quote(name),'POST',(ROOT/row['path']).read_bytes(),'application/octet-stream')
  assert asset['state']=='uploaded' and asset['size']==row['bytes'] and asset.get('digest')=='sha256:'+row['sha256'],name
  receipt['assets']=[x for x in receipt['assets'] if x['name']!=name]+[{'id':asset['id'],'name':name,'sha256':row['sha256'],'bytes':row['bytes'],'url':asset['browser_download_url']}];save();print('Verified uploaded asset '+name,flush=True)
 if obj['draft']:obj=api('/repos/'+REPO+'/releases/'+str(receipt['release_id']),'PATCH',{'draft':False})
 assert not obj['draft'] and obj['prerelease']
 receipt.update(release=obj['html_url'],published_at=obj['published_at']);save()
 # Draft assets use temporary untagged URLs. Refresh after publication.
 published_assets={x['id']:x for x in api('/repos/'+REPO+'/releases/'+str(receipt['release_id']))['assets']}
 for item in receipt['assets']:item['url']=published_assets[item['id']]['browser_download_url']
 save()
 # Anonymous downloads avoid forwarding any API credential to asset CDNs.
 for item in receipt['assets']:
  for attempt in range(4):
   try:
    req=urllib.request.Request(item['url'],headers={'User-Agent':'ClipMesh-public-download-check'})
    digest=hashlib.sha256();total=0
    with urllib.request.urlopen(req,timeout=180) as res:
     while True:
      chunk=res.read(1024*1024)
      if not chunk:break
      total+=len(chunk);digest.update(chunk)
    assert total==item['bytes'] and digest.hexdigest()==item['sha256'],item['name']
    item['anonymous_download_verified']=True;save();print('Verified public download '+item['name'],flush=True);break
   except urllib.error.HTTPError as e:
    if e.code not in {404,429,500,502,503,504} or attempt==3:raise RuntimeError('Anonymous download failed: '+item['name']+' HTTP '+str(e.code)) from None
    time.sleep(2*(attempt+1))
 receipt['all_public_downloads_verified']=True;save();print(json.dumps({'release':receipt['release'],'commit':head,'verified_assets':len(receipt['assets'])}),flush=True)
if __name__=='__main__':main()
