#!/usr/bin/env ruby
# Regenerate from a clean checkout of the pinned Syncular revision with Cargo's crates.io cache.
require 'open3'
require 'tmpdir'

source = File.expand_path(ARGV.fetch(0))
Dir.chdir(__dir__)
build = File.read('../../packages/syncular-android/build-native.sh')
revision = build.match(/^revision=(\w+)$/)[1]
rust = build.match(/rustc --version .* = ([\d.]+)/)[1]
pin = File.read('../../packages/syncular-android/native-bundle.properties')[/^inputsSha256=(\w+)/, 1]
abort 'Expected a clean pinned Syncular checkout' unless
  IO.popen(['git', '-C', source, 'rev-parse', 'HEAD'], &:read).strip == revision &&
  system('git', '-C', source, 'diff', '--quiet', 'HEAD', '--', 'rust')

packages = Dir.mktmpdir do |dir|
  # Match build-native.sh: the Android patch also changes Cargo features.
  export = Open3.pipeline(['git', '-C', source, 'archive', revision, 'rust'], ['tar', '-x', '-C', dir])
  abort 'Syncular export failed' unless export.all?(&:success?)
  patch = File.expand_path('../../packages/syncular-android/native/syncular-ffi-split-round.patch')
  abort 'Syncular patch failed' unless system({'GIT_CEILING_DIRECTORIES' => File.dirname(dir)}, 'git', '-C', dir, 'apply', patch)
  %w[aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android].flat_map do |target|
    tree, status = Open3.capture2('cargo', "+#{rust}", 'tree', '--locked', '--manifest-path', "#{dir}/rust/Cargo.toml",
      '-p', 'syncular-ffi', '--features', 'native-transport', '--target', target, '-e', 'normal,no-proc-macro',
      '--prefix', 'none', '--no-dedupe', '--format', '{p}|{l}')
    abort "Cargo tree failed for #{target}" unless status.success?
    tree.lines.map { |line| line.strip.sub(/ \(.*?\)\|/, '|') }
  end.uniq.sort
end

texts = Hash.new { |h, text| h[text] = [] }
cache = ENV.fetch('CARGO_HOME', File.expand_path('~/.cargo'))
packages.each do |row|
  package, license = row.split('|')
  next if package.start_with?('syncular-') && license == 'Apache-2.0'
  name = package.sub(' v', '-')
  dir = Dir["#{cache}/registry/src/index.crates.io-*/#{name}"].first or abort "Missing #{name}"
  files = Dir["#{dir}/**/{COPYRIGHT*,NOTICE*}"]
  # Choose Apache for dual-licensed crates. Include all terms for combined licenses (notably ring).
  unless license.split(/ OR |\//).include?('Apache-2.0')
    licenses = Dir["#{dir}/**/{LICENSE*,LICENCE*,COPYING*}"]
    abort "Review #{row}" if licenses.empty?
    files.concat(licenses)
  end
  files.sort.each do |file|
    text = File.read(file).lines.map(&:rstrip).join("\n").strip
    texts[text] << "#{package} — #{file.delete_prefix(dir + '/')}"
  end
end

File.open('Syncular.txt', 'w') do |out|
  out.puts <<~HEADER
    Syncular — https://github.com/syncular/syncular/tree/#{revision}
    MyMada modifies the FFI to split sync rounds and make local authority optional.
    Native inputs: #{pin}
    Rust #{rust} standard library © The Rust Project Developers, Apache-2.0.
    Standard library notices: https://github.com/rust-lang/rust/tree/#{rust}/library
    Rust core Unicode tables © 1991-2024 Unicode, Inc. See Unicode License V3 below.
    SQLite (public domain): https://sqlite.org/copyright.html
    Apache-2.0 terms are included separately. Where offered as an alternative, Apache-2.0 is used.

  HEADER
  out.puts packages.map { |row| row.sub('|', ' — ') }
  texts.each { |text, names| out.puts "\n#{names.join("\n")}\n\n#{text}" }
end
