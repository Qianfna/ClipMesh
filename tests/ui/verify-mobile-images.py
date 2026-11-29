"""Exercise actual native previews, then verify the exact release APK with the same synthetic history."""
from pathlib import Path
import importlib.util,json,re,hashlib,time,subprocess,sys,os
ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('clipmesh_ui_helpers',ROOT/'tests/ui/verify-mobile-home.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
OUT=Path(os.environ.get('CLIPMESH_IMAGES_QA_OUTPUT',str(ROOT/'build/qa/mobile-images-062')));OUT.mkdir(parents=True,exist_ok=True)
h.OUT=OUT
h.guard()
if '--release-only' not in sys.argv:
 for file in ['android/app/build/outputs/apk/debug/app-debug.apk','android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
  h.check('Success' in h.adb('install','-r',str(ROOT/file)),'installed_'+Path(file).name)
 h.shell('input keyevent 82');h.shell('am force-stop com.clipmesh.android')
 # The project-owned AVD contains synthetic fixtures only. No physical device is touched.
 h.check('Success' in h.shell('pm clear com.clipmesh.android'),'cleared_owned_test_app')
 command=[h.ADB,'-s',h.SERIAL,'shell','am','instrument','-w','-e','scenario','history-images','com.clipmesh.android.test/com.clipmesh.android.SecurityInstrumentation']
 result=subprocess.run(command,capture_output=True,timeout=150).stdout.decode('utf-8','replace')
 match=re.search(r'history_preview_results=(\{[^\r\n]+\})',result)
 if not match:
  error=re.search(r'history_preview_error=([^\r\n]+)',result)
  raise AssertionError(error.group(1) if error else result[-1000:])
 native=json.loads(match.group(1));assert native and all(native.values())
 print(str(len(native))+' native image-preview checks passed',flush=True)
 (OUT/'native-results.json').write_text(json.dumps(native,indent=2),encoding='utf-8')
else:
 native=json.loads((OUT/'native-results.json').read_text(encoding='utf-8'))
# Stop the instrumentation target before replacing its APK and launching the release UI.
h.shell('am force-stop com.clipmesh.android')
apk=ROOT/'android/app/build/outputs/apk/release/app-release.apk'
h.check('Success' in h.adb('install','-r',str(apk)),'installed_final_release_apk')
h.shell('am force-stop com.clipmesh.android');h.shell('input keyevent 224');h.shell('wm dismiss-keyguard');h.start()
# Keystore availability can lag the package replacement/unlock event on the AVD.
# Retry once without changing any fixture files; persistent failure is still fatal.
if h.nodes('受保护数据暂时无法读取'):
 h.shell('am force-stop com.clipmesh.android');time.sleep(.6);h.start()
h.tap('历史');h.tap('图片')
# The release build must decode the same protected fixtures, rather than only creating ImageViews.
for attempt in range(20):
 tree=h.dump();images=[n for n in tree.iter('node') if n.get('resource-id','').endswith('/history_image_thumbnail')]
 loading=any(n.get('text')=='正在加载图片' for n in tree.iter('node'))
 if images and not loading:break
 time.sleep(.2)
h.check(bool(images),'release_image_filter_has_previews')
h.shot('images-release')
first=images[0];bounds=h.bounds(first)
h.check(first.get('content-desc')=='历史图片预览','release_preview_accessibility_label')
h.tap('文本');h.check(not h.nodes(rid='history_image_thumbnail'),'release_text_filter_excludes_image_slots')
h.tap('全部');time.sleep(.6);h.check(bool(h.nodes(rid='history_image_thumbnail')),'release_all_filter_has_previews');h.shot('all-release')
report={'version':os.environ.get('CLIPMESH_TEST_VERSION','0.6.2'),'apk_sha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'native_checks':native,'release_ui_checks':h.checks,'preview_bounds':bounds,'expected_quadrants':[[228,87,46],[31,122,140],[242,193,78],[91,95,151]],'physical_phone_tested':False}
(OUT/'ui-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
print('Final release APK image filters verified; screenshots ready for rendered-pixel validation',flush=True)
