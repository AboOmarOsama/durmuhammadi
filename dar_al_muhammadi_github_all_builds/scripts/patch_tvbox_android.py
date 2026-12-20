import glob, os, shutil

BASE_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
manifest_path = os.path.join(BASE_DIR, 'tvbox', 'android', 'app', 'src', 'main', 'AndroidManifest.xml')
m = open(manifest_path, 'r', encoding='utf-8').read()

perms = [
    '<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />',
    '<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />',
    '<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />',
    '<uses-permission android:name="android.permission.WAKE_LOCK" />',
]
for p in perms:
    if p not in m:
        m = m.replace('<application', p + '\n    <application', 1)

if 'usesCleartextTraffic' not in m:
    m = m.replace('<application', '<application android:usesCleartextTraffic="true"', 1)

extra_cats = (
    '                <category android:name="android.intent.category.HOME" />\n'
    '                <category android:name="android.intent.category.DEFAULT" />\n'
    '                <category android:name="android.intent.category.LEANBACK_LAUNCHER" />\n'
)
if 'android.intent.category.HOME' not in m:
    m = m.replace(
        '<category android:name="android.intent.category.LAUNCHER" />',
        '<category android:name="android.intent.category.LAUNCHER" />\n' + extra_cats,
        1
    )

open(manifest_path, 'w', encoding='utf-8').write(m)
print('Patched TV Box AndroidManifest.xml at', manifest_path)

java_glob = os.path.join(BASE_DIR, 'tvbox', 'android', 'app', 'src', 'main', 'java', '**', 'MainActivity.java')
lan_server_src = os.path.join(BASE_DIR, 'scripts', 'LocalLanServer.java')

for jf in glob.glob(java_glob, recursive=True):
    pkg_dir = os.path.dirname(jf)
    shutil.copy(lan_server_src, os.path.join(pkg_dir, 'LocalLanServer.java'))
    code = (
        'package sy.damascus.daralmuhammadi.tv;\n\n'
        'import android.os.Bundle;\n'
        'import android.view.View;\n'
        'import android.view.WindowManager;\n'
        'import com.getcapacitor.BridgeActivity;\n\n'
        'public class MainActivity extends BridgeActivity {\n'
        '    private LocalLanServer lanServer;\n'
        '    @Override\n'
        '    public void onCreate(Bundle savedInstanceState) {\n'
        '        super.onCreate(savedInstanceState);\n'
        '        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);\n'
        '        getWindow().getDecorView().setSystemUiVisibility(\n'
        '            View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY\n'
        '        );\n'
        '        lanServer = new LocalLanServer(this, 8080);\n'
        '        lanServer.start();\n'
        '    }\n'
        '    @Override\n'
        '    public void onDestroy() {\n'
        '        if (lanServer != null) lanServer.stop();\n'
        '        super.onDestroy();\n'
        '    }\n'
        '}\n'
    )
    open(jf, 'w', encoding='utf-8').write(code)
    print('Patched MainActivity.java + installed LocalLanServer.java in', pkg_dir)
