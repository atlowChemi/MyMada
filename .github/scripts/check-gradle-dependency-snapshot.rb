#!/usr/bin/env ruby
require 'tmpdir'
require 'fileutils'
require 'yaml'

script = File.expand_path('gradle-dependency-snapshot.sh', __dir__)
Dir.mktmpdir do |dir|
  source = File.join(dir, 'source')
  target = File.join(dir, 'target')
  %w[caches/modules-2/files-2.1/example/artifact.jar caches/modules-2/metadata/descriptor.bin wrapper/dists/gradle/bin/gradle].each do |path|
    FileUtils.mkdir_p(File.dirname(File.join(source, path)))
    File.write(File.join(source, path), path)
  end
  File.write(File.join(source, 'gradle.properties'), 'secret')
  File.write(File.join(source, 'caches/modules-2/modules-2.lock'), 'lock')
  FileUtils.mkdir_p(File.join(target, 'caches/modules-2'))
  File.write(File.join(target, 'caches/modules-2/stale'), 'stale')
  archive = File.join(dir, 'snapshot.tgz')
  abort 'Pack failed' unless system({'GRADLE_USER_HOME' => source}, 'bash', script, 'pack', archive)
  abort 'Restore failed' unless system({'GRADLE_USER_HOME' => target}, 'bash', script, 'restore', archive)
  expected = Dir.glob("#{source}/**/*").select { |p| File.file?(p) && !p.end_with?('.lock', 'gradle.properties') }
  expected.each do |path|
    abort "Snapshot lost #{path}" unless File.read(path) == File.read(path.sub(source, target))
  end
  %w[gradle.properties caches/modules-2/modules-2.lock caches/modules-2/stale].each do |path|
    abort "Unexpected snapshot file: #{path}" if File.exist?(File.join(target, path))
  end
end

workflow = YAML.load_file('.github/workflows/android-build.yml')
steps = workflow.fetch('jobs').fetch('emulator').fetch('steps')
steps.each do |step|
  step.fetch('run', '').lines.grep(/\.\/gradlew/).each do |line|
    abort 'Emulator preparation can access Maven' unless line.include?('--offline')
  end
end
smoke = File.read('.github/scripts/emulator-smoke.sh')
abort 'Instrumentation can access Maven' unless smoke.include?("test_args+=('--offline'")
download = steps.find { |s| s['name'] == 'Download build dependency snapshot' }
abort 'Reruns must accept prior successful build attempts' unless download.fetch('with').fetch('pattern').end_with?('-*')
puts 'Dependency snapshot: round trip, metadata replacement, credential exclusion, offline consumers and rerun reuse passed'
