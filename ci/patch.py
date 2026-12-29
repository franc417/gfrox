# Turns the sources into the emulator test copy. Never committed to a real branch.
import shutil
def sub(path, old, new):
    s = open(path).read()
    assert s.count(old) == 1, (path, old)
    open(path, "w").write(s.replace(old, new))
src = "app/src/main/java/com/gfrox/mpesa/"
svc = src + "UssdService.kt"
sub(svc, 'setOf("com.android.phone")', 'setOf("com.android.phone", "com.gfrox.mpesa")')
# Only dialogs, never the app's own screens, which share the test package.
sub(svc, 'roots.firstOrNull { it.packageName?.toString() in PHONE_APPS }',
    'roots.firstOrNull { it.packageName?.toString() in PHONE_APPS && it.findAccessibilityNodeInfosByViewId("android:id/message").isNotEmpty() }')
sub(svc, 'ctx.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(code))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))',
    'ctx.startActivity(Intent(ctx, FakeUssdActivity::class.java).putExtra("code", code).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))')
cover = src + "Cover.kt"
# named by hand: R8 renames classes, so the default toString of an object is unreadable
sub(cover, 'state.value = summary to next',
    'android.util.Log.i("cover", "state " + when (next) { CoverState.Working -> "working"; is CoverState.Choose -> "choose " + next.title.replace("\\n", " ").take(40) + " " + next.options.map { it.label }; is CoverState.Warn -> "warn"; is CoverState.Result -> "result " + next.title + ": " + next.message.take(90) }); state.value = summary to next')
sub(cover, 'Modifier.fillMaxWidth().clickable { actions.pick(option) }',
    'Modifier.fillMaxWidth().then(spot("opt-${option.key}")).clickable { actions.pick(option) }')
sub(cover, 'Button(onClick = actions.proceed, modifier = wide)', 'Button(onClick = actions.proceed, modifier = wide.then(spot("continue")))')
sub(cover, 'Button(onClick = actions.retry, modifier = wide)', 'Button(onClick = actions.retry, modifier = wide.then(spot("retry")))')
sub(cover, 'TextButton(onClick = actions.home, modifier = Modifier.fillMaxWidth())',
    'TextButton(onClick = actions.home, modifier = Modifier.fillMaxWidth().then(spot("home")))')
sub(cover, 'Button(onClick = actions.home, modifier = wide)', 'Button(onClick = actions.home, modifier = wide.then(spot("done")))')
sub(cover, 'TextButton(onClick = actions.cancel) { Text("Cancel") }', 'TextButton(onClick = actions.cancel, modifier = spot("cancel")) { Text("Cancel") }')
sub(svc, 'if (cover == null && !Repo.visible) return',
    'Log.i("cover", "sweep visible=" + Repo.visible + " covered=" + (cover != null) + " dialog=" + (dialog() != null)); if (cover == null && !Repo.visible) return')
shutil.copy("ci/FakeUssdActivity.kt", src)
shutil.copy("ci/Spot.kt", src)
sub("app/src/main/res/xml/ussd_service.xml", 'packageNames="com.android.phone"', 'packageNames="com.android.phone,com.gfrox.mpesa"')
sub("app/src/main/AndroidManifest.xml", "</application>",
    '<activity android:name=".FakeUssdActivity" android:theme="@android:style/Theme.Translucent.NoTitleBar" />\n    </application>')
# never offered an update: the released build is newer than this test copy's run number
sub("app/build.gradle.kts", 'versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()', 'versionCode = 100000')
# the update check goes to a stand-in server on the test host, over plain http
sub(src + "Updater.kt", '"https://github.com/franc417/gfrox/releases/download/latest/"', '"http://10.0.2.2:8000/"')
sub("app/src/main/AndroidManifest.xml", "<application\n", '<application android:usesCleartextTraffic="true"\n')
