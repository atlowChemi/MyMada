#!/usr/bin/env ruby
require 'json'
require 'tmpdir'
require 'fileutils'
require 'open3'

runner = File.expand_path('run-android-shard.rb', __dir__)
Dir.mktmpdir('shard-runner') do |dir|
  scripts = File.join(dir, '.github/scripts')
  FileUtils.mkdir_p(scripts)
  File.write(File.join(scripts, 'emulator-smoke.sh'), <<~'SH')
    set -eu
    printf '%s|%s|%s|%s\n' "$TEST_CLASSES" "$TEST_PACKAGES" "$PERMISSION_ROUTE" "$TEST_MODULE" >> executed
    printf '%s\n' "$TEST_CLASSES" > "$EVIDENCE_DIR/evidence.txt"
    test "$TEST_CLASSES" != fail
  SH
  File.write(File.join(scripts, 'reset-android-group.sh'), <<~'SH')
    set -eu
    if [ "$1" = snapshot ]; then
      mkdir -p "$2"
      echo 2 > "$2/navigation-mode.txt"
      exit
    fi
    test "$1" = reset
    test "$(cat "$SHARD_BASELINE/navigation-mode.txt")" = 2
    # The previous group's evidence must already exist before reset.
    test -f emulator-evidence/groups/first/evidence.txt
    echo "$2" >> resets
  SH
  base = {'api' => 24, 'image' => '24', 'target' => 'google_apis'}
  groups = [
    base.merge('case' => 'first', 'tests' => 'Fixture#seed', 'permission-route' => 'deny', 'module' => 'ui-android'),
    base.merge('case' => 'second', 'packages' => 'example.test')
  ]
  env = {'ANDROID_SHARD' => JSON.generate(base.merge('groups' => groups)),
         'GITHUB_STEP_SUMMARY' => File.join(dir, 'summary')}
  output, error, status = Open3.capture3(env, 'ruby', runner, chdir: dir)
  abort output + error unless status.success?
  abort 'Group state leaked or order changed' unless File.readlines(File.join(dir, 'executed')).map(&:strip) == ['Fixture#seed||deny|ui-android', '|example.test||']
  abort 'Reset missing or ran before first group' unless File.readlines(File.join(dir, 'resets')).size == 1
  abort 'Per-group result missing' unless Dir.glob(dir + '/emulator-evidence/groups/*/group-result.json').size == 2
  abort 'Early result not published' unless File.read(File.join(dir, 'summary')).include?('first | PASS')
  groups[0]['tests'] = 'fail'
  File.delete(File.join(dir, 'executed'))
  env['ANDROID_SHARD'] = JSON.generate(base.merge('groups' => groups))
  output, error, status = Open3.capture3(env, 'ruby', runner, chdir: dir)
  abort 'Failure did not stop the shard' if status.success? || File.readlines(File.join(dir, 'executed')).size != 1
  abort 'Failure evidence lost' unless File.read(File.join(dir, 'emulator-evidence/groups/first/group-result.json')).include?('"passed": false')
end
puts 'Shard runner: exact order, fresh environment, reset between groups, retained evidence, early reporting, stop on failure'

# Exercise the real reset script with a fake device whose boot navigation is
# gestural and whose preceding test changed it to three-button.
reset = File.expand_path('reset-android-group.sh', __dir__)
Dir.mktmpdir('shard-reset') do |dir|
  FileUtils.mkdir_p(File.join(dir, '.github/scripts'))
  File.write(File.join(dir, '.github/scripts/emulator-health.sh'), "exit 0\n")
  File.write(File.join(dir, 'navigation'), "2\n")
  File.write(File.join(dir, 'timeout'), "#!/bin/sh\nshift 3\nexec \"$@\"\n")
  File.write(File.join(dir, 'adb'), <<~'SH')
    #!/bin/sh
    case "$*" in
      "shell settings get secure navigation_mode") cat "$RESET_TEST_DIR/navigation" ;;
      "shell getprop ro.build.version.sdk") echo 37 ;;
      "shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural") echo 2 > "$RESET_TEST_DIR/navigation" ;;
      "shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton") echo 0 > "$RESET_TEST_DIR/navigation" ;;
    esac
  SH
  FileUtils.chmod(0755, [File.join(dir, 'timeout'), File.join(dir, 'adb')])
  baseline = File.join(dir, 'baseline')
  env = {'PATH' => "#{dir}:#{ENV.fetch('PATH')}", 'RESET_TEST_DIR' => dir, 'SHARD_BASELINE' => baseline}
  output, error, status = Open3.capture3(env, 'bash', reset, 'snapshot', baseline, chdir: dir)
  abort output + error unless status.success?
  File.write(File.join(dir, 'navigation'), "0\n")
  output, error, status = Open3.capture3(env, 'bash', reset, 'reset', File.join(dir, 'group'), chdir: dir)
  abort output + error unless status.success?
  abort 'Reset changed boot navigation' unless File.read(File.join(dir, 'navigation')).strip == '2'
end
puts 'Device reset restores observed boot navigation instead of imposing three-button mode'
