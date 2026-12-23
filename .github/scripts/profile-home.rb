root = "#{ARGV.fetch(0)}/src/main/java/atlow/chemi/mymada"
def inject(path, probes)
  text = File.read(path)
  probes.each do |anchor, snippet|
    abort "Missing #{anchor}" unless text.sub!(anchor) { |match| "#{match}\n        #{snippet}" }
  end
  File.write(path, text)
end
app = "#{root}/Applicatio.kt"
inject(app, {
  'override fun attachBaseContext(base: Context) {' => 'LaunchProbe.mark("attach")',
  'super.attachBaseContext(LocalHelper.onAttachApplication(base))' => 'LaunchProbe.mark("providers")',
  'super.onCreate()' => 'LaunchProbe.mark("application")',
  /^        registerActivityLifecycleCallbacks\(DetectionStatus\)/ => 'LaunchProbe.mark("network")',
  /^            ListenerAccess.rebind\(this\)\n        }/ => 'LaunchProbe.mark("appDone")'
})
if File.exist?("#{root}/sync/AppSync.kt")
  inject(app, {
    'clearLegacyCrashUserId { FirebaseCrashlytics.getInstance().setUserId(it) }' => 'LaunchProbe.mark("tags")',
    /^        \)(?=\n        atlow.*preserveLegacyIdentity)/ => 'LaunchProbe.mark("identity")',
    'MyFirebaseMessagingService.preserveLegacyIdentity(this)' => 'LaunchProbe.mark("syncRegister")',
    'AppSync.register(atlow.chemi.mymada.dictionary.DictionarySync.spec)' => 'LaunchProbe.mark("syncInstall")',
    'AppSync.install(this)' => 'LaunchProbe.mark("remoteConfig")',
    'PublicAssets.refresh()' => 'LaunchProbe.mark("callbacks")',
    /^            }\)(?=\n        registerActivityLifecycleCallbacks)/ => 'LaunchProbe.mark("observers")'
  })
  inject("#{root}/sync/AppSync.kt", {
    'if (++started == 1) foreground(app, true)' => 'atlow.chemi.mymada.LaunchProbe.mark("foregroundDone")'
  })
  path = "#{root}/sync/AppSync.kt"
  File.write(path, File.read(path).sub('if (++started == 1)', "atlow.chemi.mymada.LaunchProbe.mark(\"foreground\")\n                if (++started == 1)"))
end
File.open(app, 'a') { |f| f.puts <<~'KT'

  internal object LaunchProbe {
      private val samples = StringBuilder(1024)
      private var finished = false
      fun mark(stage: String) {
          if (finished) return
          val wall = android.os.SystemClock.elapsedRealtimeNanos()
          val cpu = android.os.Debug.threadCpuTimeNanos()
          samples.append(stage).append(':').append(wall).append(':').append(cpu).append(' ')
          if (stage == "resumed") android.util.Log.w("HomeProbe", samples.toString())
      }
      fun preDraw() {
          if (finished) return
          mark("preDraw")
          finished = true
          android.util.Log.w("HomeProbe", samples.toString())
      }
  }
KT
}
inject("#{root}/HomePage.kt", {
  'override fun onCreate(savedInstanceState: Bundle?) {' => 'LaunchProbe.mark("home")',
  'super.onCreate(savedInstanceState)' => 'LaunchProbe.mark("route")',
  'rateUs.app_launched(this)' => 'LaunchProbe.mark("messaging")',
  'FirebaseAnalytics.getInstance(applicationContext)' => 'LaunchProbe.mark("content")',
  'HomeContent.install(this)' => 'LaunchProbe.mark("prompts")',
  /^        }(?=\n    }\n\n    override fun on(?:Resume|NewIntent))/ => 'LaunchProbe.mark("homeDone")',
  /^    }(?=\n\n    override fun on(?:Resume|NewIntent))/ => <<~'KT'
    override fun onPostResume() {
        super.onPostResume()
        LaunchProbe.mark("resumed")
        val decor = window.decorView
        decor.viewTreeObserver.addOnPreDrawListener {
            LaunchProbe.preDraw()
            true
        }
    }
  KT
})
