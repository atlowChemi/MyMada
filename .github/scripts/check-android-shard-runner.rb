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
    printf '%s|%s|%s\n' "$TEST_CLASSES" "$TEST_PACKAGES" "$PERMISSION_ROUTE" >> executed
    printf '%s\n' "$TEST_CLASSES" > "$EVIDENCE_DIR/evidence.txt"
    test "$TEST_CLASSES" != fail
  SH
  File.write(File.join(scripts, 'reset-android-group.sh'), <<~'SH')
    set -eu
    # The previous group's evidence must already exist before reset.
    test -f emulator-evidence/groups/first/evidence.txt
    echo "$1" >> resets
  SH
  base = {'api' => 24, 'image' => '24', 'target' => 'google_apis'}
  groups = [
    base.merge('case' => 'first', 'tests' => 'Fixture#seed', 'permission-route' => 'deny'),
    base.merge('case' => 'second', 'packages' => 'example.test')
  ]
  env = {'ANDROID_SHARD' => JSON.generate(base.merge('groups' => groups)),
         'GITHUB_STEP_SUMMARY' => File.join(dir, 'summary')}
  output, error, status = Open3.capture3(env, 'ruby', runner, chdir: dir)
  abort output + error unless status.success?
  abort 'Group state leaked or order changed' unless File.readlines(File.join(dir, 'executed')).map(&:strip) == ['Fixture#seed||deny', '|example.test|']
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
