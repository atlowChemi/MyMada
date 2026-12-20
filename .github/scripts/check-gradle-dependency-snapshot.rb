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
jobs = workflow.fetch('jobs')
build_setup = jobs.fetch('build').fetch('steps').find { |s| s.fetch('uses', '').start_with?('gradle/actions/setup-gradle@') }
abort 'Build must generate dependency graph without another Gradle invocation' unless
  build_setup.fetch('with')['dependency-graph'] == 'generate-and-upload'
submission = jobs.fetch('submit-dependencies')
abort 'Only default-branch pushes may submit dependency graphs' unless
  submission.fetch('if') == "${{ github.event_name == 'push' && github.ref == 'refs/heads/master' }}" &&
  submission.fetch('needs') == 'build'
abort 'Submission must consume graphs without running source code or Gradle' unless
  submission.fetch('steps').size == 1 &&
  submission.fetch('steps').first.fetch('with')['dependency-graph'] == 'download-and-submit'
abort 'Graph failures must be visible' unless
  [build_setup, submission.fetch('steps').first].all? { |s| s.fetch('with')['dependency-graph-continue-on-failure'] == false }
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
native_name = 'android-native-candidate-${{ github.sha }}'
native_upload = jobs.fetch('build').fetch('steps').find { |s| s.dig('with', 'name') == native_name }
native_download = steps.find { |s| s.dig('with', 'name') == native_name }
abort 'Native candidate must travel with the exact build under test' unless
  native_upload&.dig('with', 'path') == native_download&.dig('with', 'path') &&
  native_download&.fetch('if') == "needs.build.outputs.native_candidate == 'true'"
%w[build emulator].each do |job|
  commands = jobs.fetch(job).fetch('steps').map { |s| s.fetch('run', '') }.join("\n")
  %w[Lock=build/native-bundle/native-bundle.properties Archive=build/native-bundle/syncular-android-native.zip].each do |property|
    abort "#{job} must verify the candidate with its lock and archive" unless
      commands.include?("ORG_GRADLE_PROJECT_syncularNative#{property}")
  end
end
puts 'Dependency snapshot: round trip, metadata replacement, credential exclusion, offline consumers and rerun reuse passed'
