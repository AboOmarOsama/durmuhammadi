manifest_path = 'controller/android/app/src/main/AndroidManifest.xml'
m = open(manifest_path, 'r', encoding='utf-8').read()
if 'usesCleartextTraffic' not in m:
    m = m.replace('<application', '<application android:usesCleartextTraffic="true"', 1)
open(manifest_path, 'w', encoding='utf-8').write(m)
print('Patched Controller AndroidManifest.xml')
