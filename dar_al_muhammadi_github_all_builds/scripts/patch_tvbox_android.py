import glob

manifest_path = 'tvbox/android/app/src/main/AndroidManifest.xml'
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
print('Patched TV Box AndroidManifest.xml')

for jf in glob.glob('tvbox/android/app/src/main/java/**/MainActivity.java', recursive=True):
    code = open(jf, 'r', encoding='utf-8').read()
    if 'FLAG_KEEP_SCREEN_ON' not in code:
        code = code.replace(
            'public class MainActivity extends BridgeActivity {}',
            'import android.os.Bundle;\nimport android.view.WindowManager;\n\n'
            'public class MainActivity extends BridgeActivity {\n'
            '    @Override\n'
            '    public void onCreate(Bundle savedInstanceState) {\n'
            '        super.onCreate(savedInstanceState);\n'
            '        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);\n'
            '    }\n'
            '}'
        )
        open(jf, 'w', encoding='utf-8').write(code)
        print('Patched', jf)
