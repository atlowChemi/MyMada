#!/usr/bin/env ruby
require 'open3'
require 'tmpdir'

# Exercise the real watchdog block without Android; capture2e waits for EOF on
# inherited output pipes, just like the Actions runner.
source = File.read(File.join(__dir__, 'emulator-smoke.sh'))
block = source[/^  \(\n.*?^  \) &\n  watchdog=\$!/m]
abort 'Watchdog block not found' unless block
Dir.mktmpdir('watchdog-check') do |dir|
  setup = <<~SH
    set -euo pipefail
    out=#{dir}
    phase=test
    dump_app_threads() { echo diagnostic; }
    adb() { :; }
  SH
  start = Process.clock_gettime(Process::CLOCK_MONOTONIC)
  output, status = Open3.capture2e('bash', '-c', setup + "test_timeout=33\n" + block + "\n" + <<~SH)
    # Allow the background shell to install its signal handler.
    sleep 0.2
    kill "$watchdog"
    wait "$watchdog" || true
  SH
  elapsed = Process.clock_gettime(Process::CLOCK_MONOTONIC) - start
  abort "Cancelled watchdog held log pipe for #{elapsed}s: #{output}" unless status.success? && elapsed < 2
  abort 'Cancelled watchdog collected diagnostics' if output.include?('diagnostic')
  output, status = Open3.capture2e('bash', '-c', setup + "test_timeout=31\n" + block + "\nwait \"$watchdog\"\n")
  abort "Live watchdog lost diagnostics: #{output}" unless status.success? && output.include?('diagnostic')
end
puts 'Watchdog cancellation closes log pipes; live watchdog retains diagnostics'
