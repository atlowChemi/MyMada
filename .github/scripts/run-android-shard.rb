#!/usr/bin/env ruby
require 'json'
require 'fileutils'

shard = JSON.parse(ENV.fetch('ANDROID_SHARD'))
groups = shard.fetch('groups')
abort 'Empty shard' if groups.empty?
fields = {
  'font' => 'FONT_SCALE', 'page-size' => 'EXPECT_PAGE_SIZE', 'rotation' => 'CAPTURE_ROTATION',
  'tests' => 'TEST_CLASSES', 'packages' => 'TEST_PACKAGES', 'exclude' => 'TEST_EXCLUDE',
  'permission-route' => 'PERMISSION_ROUTE', 'call-source' => 'CALL_SOURCE',
  'listeners' => 'LISTENER_FIXTURE', 'overlay' => 'OVERLAY_FIXTURE',
  'external-audio' => 'EXTERNAL_AUDIO', 'language' => 'TEST_LANGUAGE',
  'grant-notifications' => 'GRANT_NOTIFICATIONS'
}
root = File.expand_path('emulator-evidence/groups')
FileUtils.mkdir_p(root)
baseline = File.expand_path('emulator-evidence/boot-state')
abort 'Cannot capture boot-time device state' unless system('bash', '.github/scripts/reset-android-group.sh', 'snapshot', baseline)
if ENV['GITHUB_STEP_SUMMARY']
  File.open(ENV.fetch('GITHUB_STEP_SUMMARY'), 'a') { |file| file.puts "| Test group | Result | Execution + evidence |\n| --- | --- | --- |" }
end
groups.each_with_index do |group, index|
  name = group.fetch('case')
  abort 'Invalid group name' unless name.match?(/\A[a-z0-9-]+\z/)
  abort 'Incompatible image in shard' unless %w[api image target page-size].all? { |k| group[k].to_s == shard[k].to_s }
  out = File.join(root, name)
  FileUtils.mkdir_p(out)
  puts "::group::API#{group['api']} / #{name} (#{index + 1}/#{groups.size})"
  # Each invocation collects its evidence before the next destructive reset.
  # Keep staged reinstall phases inside one invocation, never reset between them.
  unless index.zero?
    unless system({'SHARD_BASELINE' => baseline}, 'bash', '.github/scripts/reset-android-group.sh', 'reset', out)
      warn "::error::Device reset failed before #{name}; remaining groups not run"
      exit 1
    end
  end
  env = fields.to_h { |key, variable| [variable, group.fetch(key, '').to_s] }
  env['EVIDENCE_DIR'] = out
  start = Process.clock_gettime(Process::CLOCK_MONOTONIC)
  passed = system(env, 'bash', '.github/scripts/emulator-smoke.sh')
  seconds = (Process.clock_gettime(Process::CLOCK_MONOTONIC) - start).round(1)
  result = {'group' => name, 'api' => group['api'], 'passed' => passed, 'seconds' => seconds}
  File.write(File.join(out, 'group-result.json'), JSON.pretty_generate(result) + "\n")
  if ENV['GITHUB_STEP_SUMMARY']
    File.open(ENV.fetch('GITHUB_STEP_SUMMARY'), 'a') do |file|
      file.puts "| API#{group['api']} / #{name} | #{passed ? 'PASS' : 'FAIL'} | #{seconds}s |"
    end
  end
  puts "::endgroup::"
  puts "::#{passed ? 'notice' : 'error'}::API#{group['api']} / #{name}: #{passed ? 'PASS' : 'FAIL'} in #{seconds}s"
  # A failed group can leave poisoned device state. No retries or reboot; retain
  # evidence and mark the whole shard failed rather than claiming later coverage.
  exit 1 unless passed
end
