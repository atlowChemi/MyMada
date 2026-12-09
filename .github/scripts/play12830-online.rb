require 'open3'
require 'fileutils'
require 'json'

# Observational live-service evidence, separate from asserted offline contracts.
# No chat/code writes, dictionary edits, ad clicks or SMS sends.
root = File.expand_path('play-online')
FileUtils.mkdir_p(root)
package = 'atlow.chemi.mymada'
def adb(*args)
  text, status = Open3.capture2e('timeout', '45', 'adb', '-s', 'emulator-5554', *args)
  raise "adb #{args.first}: #{text}" unless status.success?
  text
end
begin
  adb('install', '--no-streaming', 'baseline.apk')
  adb('shell', "appops set #{package} SYSTEM_ALERT_WINDOW allow")
  # The emulator starts isolated; only this explicit live phase removes its rules.
  gid, status = Open3.capture2('getent', 'group', 'ci-emulator')
  raise 'Missing isolated emulator group' unless status.success?
  gid = Integer(gid.split(':')[2])
  %w[iptables ip6tables].each do |tool|
    raise 'Host network release failed' unless system('sudo', tool, '-D', 'OUTPUT', '!', '-o', 'lo', '-m', 'owner', '--gid-owner', gid.to_s, '-j', 'REJECT')
    adb('shell', "#{tool} -w -D OUTPUT ! -o lo -j REJECT")
  end
  results = {}
  %w[home dict vital prot].each do |route|
    dir = "#{root}/#{route}"
    FileUtils.mkdir_p(dir)
    adb('shell', "am force-stop #{package}")
    xml = "<map><boolean name='oldU' value='true'/><boolean name='privacy' value='true'/><boolean name='Mapp' value='false'/><string name='lng'>en</string><set name='Tools'><string>#{route}</string></set></map>"
    File.write("#{dir}/Settings.xml", xml)
    adb('push', "#{dir}/Settings.xml", '/data/local/tmp/online-settings.xml')
    adb('shell', "U=$(stat -c %u /data/user/0/#{package}); L=$(ls -Zd /data/user/0/#{package} | awk '{print $1}'); mkdir -p /data/user/0/#{package}/shared_prefs; cp /data/local/tmp/online-settings.xml /data/user/0/#{package}/shared_prefs/Settings.xml; chown -R $U:$U /data/user/0/#{package}/shared_prefs; chcon -R $L /data/user/0/#{package}/shared_prefs")
    activity = route == 'home' ? 'HomePage' : 'UtillitiesAndTools'
    File.write("#{dir}/launch.txt", adb('shell', "am start -W -n #{package}/.#{activity}"))
    # Keep intermediate frames: a loading screen is not a successful backend result.
    deadline = Process.clock_gettime(Process::CLOCK_MONOTONIC) + 30
    sample = 0
    loop do
      adb('shell', 'uiautomator dump /sdcard/online.xml')
      adb('pull', '/sdcard/online.xml', "#{dir}/#{sample}.xml")
      adb('shell', "screencap -p /sdcard/online.png")
      adb('pull', '/sdcard/online.png', "#{dir}/#{sample}.png")
      sample += 1
      break if Process.clock_gettime(Process::CLOCK_MONOTONIC) >= deadline
    end
    File.write("#{dir}/logcat.txt", adb('logcat', '-d', '-v', 'threadtime'))
    results[route] = {samples: sample, outcome: 'requires review; capture alone is not live-service success'}
  end
  File.write("#{root}/results.json", JSON.pretty_generate(results))
ensure
  File.write("#{root}/crashes.txt", adb('logcat', '-b', 'crash', '-d', '-v', 'threadtime'))
  File.write("#{root}/package.txt", adb('shell', "dumpsys package #{package}"))
end
