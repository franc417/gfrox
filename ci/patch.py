# Turns the sources into the emulator test copy. Never committed to a real branch.
import shutil
def sub(path, old, new):
    s = open(path).read()
    assert s.count(old) == 1, (path, old)
    open(path, "w").write(s.replace(old, new))
src = "app/src/main/java/com/gfrox/mpesa/"
svc = src + "UssdService.kt"
sub(svc, 'setOf("com.android.phone")', 'setOf("com.android.phone", "com.gfrox.mpesa")')
sub(svc, 'ctx.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(code))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))',
    'ctx.startActivity(Intent(ctx, FakeUssdActivity::class.java).putExtra("code", code).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))')
LOG = 'b.postDelayed({ val p = IntArray(2); b.getLocationOnScreen(p); Log.i("cover", "%s ${p[0] + b.width / 2} ${p[1] + b.height / 2}") }, 500)'
sub(svc, "options.forEach { option -> body.addView(button(option.label) { onPick(option) }, spaced(10)) }",
    "options.forEach { option -> val b = button(option.label) { onPick(option) }; body.addView(b, spaced(10)); " + LOG % "${option.key}" + " }")
sub(svc, 'fills.forEach { (name, value, field) -> body.addView(button("$name: $value") { onAnswer(value, field) }, spaced(10)) }',
    'fills.forEach { (name, value, field) -> val b = button("$name: $value") { onAnswer(value, field) }; body.addView(b, spaced(10)); ' + LOG % "$field" + " }")
sub("app/src/main/res/xml/ussd_service.xml", 'packageNames="com.android.phone"', 'packageNames="com.android.phone,com.gfrox.mpesa"')
manifest = "app/src/main/AndroidManifest.xml"
sub(manifest, "</application>", '<activity android:name=".FakeUssdActivity" android:theme="@android:style/Theme.Material.Light.NoActionBar" />\n    </application>')
shutil.copy("ci/FakeUssdActivity.kt", src)
