require 'open3'
require 'fileutils'
require 'rexml/document'
require 'digest'

# One-off reference capture, not instrumentation or a routine CI lane.
ROOT = File.expand_path('emulator-evidence/production-reference')
PKG = 'atlow.chemi.mymada'
FileUtils.mkdir_p(ROOT)
raise 'Missing host isolation' unless File.exist?(ENV.fetch('RUNNER_TEMP') + '/mymada-isolation-ready')
raise 'Reference hash mismatch' unless Digest::SHA256.file('reference.apk').hexdigest ==
  'b08c3d812f4781cfc667edf4240c917350c8083ea91cdb95bc971e0524c09179'

def adb(*args)
  out, status = Open3.capture2e('timeout', '45', 'adb', '-s', 'emulator-5554', *args)
  raise "adb #{args.inspect} exited #{status.exitstatus}: #{out}" unless status.success?
  out
end

def nodes
  adb('shell', 'uiautomator dump /sdcard/reference.xml')
  adb('pull', '/sdcard/reference.xml', ROOT + '/latest-hierarchy.xml')
  xml = File.read(ROOT + '/latest-hierarchy.xml')
  [xml, REXML::Document.new(xml).get_elements('//node')]
end

def capture(dir, name)
  xml, tree = nodes
  raise 'App content not visible' unless tree.any? { |n| n.attributes['package'] == PKG }
  texts = tree.select { |n| n.attributes['package'] == PKG }.map { |n| n.attributes['text'] }.join(' ')
  hebrew = texts.match?(/[\u0590-\u05ff]/)
  raise "Wrong displayed language in #{dir}" unless hebrew == dir.include?('-he-')
  windows = adb('shell', 'dumpsys window windows')
  raise 'Starting window still present' if windows.include?("Splash Screen #{PKG}")
  bytes, status = Open3.capture2('timeout', '45', 'adb', '-s', 'emulator-5554', 'exec-out', 'screencap', '-p', binmode: true)
  raise 'Screenshot failed' unless status.success? && bytes.start_with?("\x89PNG".b)
  File.write("#{dir}/#{name}.xml", xml)
  File.binwrite("#{dir}/#{name}.png", bytes)
end

def tap_node(node)
  raise 'Missing target' unless node
  l, t, r, b = node.attributes['bounds'].scan(/\d+/).map(&:to_i)
  raise 'Empty target' unless r > l && b > t
  adb('shell', "input tap #{(l+r)/2} #{(t+b)/2}")
end

def launch(dir, language, route)
  font = adb('shell', 'settings get system font_scale').strip
  raise 'Invalid font scale' unless %w[1.0 1.5 2.0].include?(font)
  File.write("#{dir}/locale.txt", adb('shell',
    "CLASSPATH=/data/local/tmp/reference-helper-app.apk:/data/local/tmp/reference-helper-test.apk app_process /system/bin atlow.chemi.mymada.ReferenceLocale #{language} #{font}"))
  adb('shell', "am force-stop #{PKG}")
  xml = "<map><string name='lng'>#{language}</string><boolean name='oldU' value='true'/><boolean name='privacy' value='true'/><boolean name='Mapp' value='false'/><set name='Tools'><string>#{route}</string></set><boolean name='not' value='true'/><boolean name='win' value='true'/><boolean name='ride' value='false'/><boolean name='loop' value='false'/><boolean name='killS' value='false'/><string name='timeK'>6</string><boolean name='volumeApp' value='false'/><int name='volumeAppNum' value='2'/><boolean name='cut' value='false'/><boolean name='stat' value='false'/><boolean name='statVib' value='false'/><boolean name='callT4' value='true'/><boolean name='callT6' value='true'/></map>"
  File.write("#{dir}/fixture.xml", xml)
  adb('push', "#{dir}/fixture.xml", '/data/local/tmp/reference-settings.xml')
  adb('shell', "U=$(stat -c %u /data/user/0/#{PKG}); mkdir -p /data/user/0/#{PKG}/shared_prefs; cp /data/local/tmp/reference-settings.xml /data/user/0/#{PKG}/shared_prefs/Settings.xml; rm -f /data/user/0/#{PKG}/shared_prefs/Settings.xml.bak; chown -R $U:$U /data/user/0/#{PKG}/shared_prefs; restorecon -R /data/user/0/#{PKG}/shared_prefs")
  activity = route == 'settings' ? 'SettingsPage' : 'UtillitiesAndTools'
  File.write("#{dir}/launch.txt", adb('shell', "am start -W -n #{PKG}/.#{activity}"))
end

begin
  Open3.capture2e('adb', '-s', 'emulator-5554', 'root')
  adb('wait-for-device')
  raise 'Not root' unless adb('shell', 'id -u').strip == '0'
  adb('shell', 'iptables -w -I OUTPUT ! -o lo -j REJECT && ip6tables -w -I OUTPUT ! -o lo -j REJECT')
  adb('shell', 'iptables -w -C OUTPUT ! -o lo -j REJECT && ip6tables -w -C OUTPUT ! -o lo -j REJECT')
  raise 'Preflight failed' unless system('bash', '.github/scripts/emulator-health.sh', 'preflight', ROOT + '/health')
  adb('push', Dir.glob('reference-helper/**/app-debug.apk').fetch(0), '/data/local/tmp/reference-helper-app.apk')
  adb('push', Dir.glob('reference-helper/**/app-debug-androidTest.apk').fetch(0), '/data/local/tmp/reference-helper-test.apk')
  adb('install', '--no-streaming', 'reference.apk')
  package = adb('shell', "dumpsys package #{PKG}")
  raise 'Wrong version' unless package.include?('versionCode=12822')
  File.write(ROOT + '/package.txt', package)
  File.write(ROOT + '/device.txt', adb('shell', 'getprop ro.build.fingerprint; wm size; wm density; settings get system system_locales'))
  adb('shell', "appops set #{PKG} SYSTEM_ALERT_WINDOW allow")
  adb('shell', 'settings put system accelerometer_rotation 0')
  %w[1.0 1.5].product(%w[0 1], %w[en he], %w[apgar glaz]).each do |font, rotation, language, route|
    dir = "#{ROOT}/#{route}-#{language}-font#{font}-rotation#{rotation}"
    FileUtils.mkdir_p(dir)
    adb('shell', "settings put system font_scale #{font}; settings put system user_rotation #{rotation}")
    launch(dir, language, route)
    capture(dir, 'default')
  end
  %w[1.0 1.5 2.0].product(%w[en he]).each do |font, language|
    dir = "#{ROOT}/settings-#{language}-font#{font}"
    FileUtils.mkdir_p(dir)
    adb('shell', "settings put system font_scale #{font}; settings put system user_rotation 0")
    launch(dir, language, 'settings')
    capture(dir, 'notifications')
    tap_node(nodes.last.find { |n| n.attributes['class'] == 'android.widget.ImageButton' })
    title = language == 'en' ? 'Advanced settings' : 'הגדרות מתקדמות'
    tap_node(nodes.last.find { |n| n.attributes['text'] == title && n.attributes['class'].include?('CheckedTextView') })
    capture(dir, 'advanced')
  end
  raise 'Postflight failed' unless system('bash', '.github/scripts/emulator-health.sh', 'postflight', ROOT + '/health')
ensure
  File.write(ROOT + '/logcat.txt', adb('logcat', '-b', 'all', '-d', '-v', 'threadtime'))
  File.write(ROOT + '/hashes.txt', Dir.glob(ROOT + '/**/*').select { |p| File.file?(p) }.map { |p| "#{Digest::SHA256.file(p).hexdigest}  #{p}" }.join("\n"))
end
