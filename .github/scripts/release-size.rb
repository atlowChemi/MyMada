#!/usr/bin/env ruby
require 'json'
require 'digest'
require 'open3'

def entries(path)
  text, error, status = Open3.capture3('zipinfo', '-l', path)
  raise error unless status.success?
  text.lines.map do |line|
    next unless line.start_with?('-')
    fields = line.split(/\s+/, 10)
    {
      name: fields.fetch(9).strip,
      unpacked_bytes: Integer(fields.fetch(3)),
      compressed_bytes: Integer(fields.fetch(5))
    }
  end.compact
end

def category(name)
  case name
  when /\.dex\z/ then 'dex'
  when %r{(?:\A|/)lib/} then 'native'
  when %r{(?:\A|/)assets/} then 'assets'
  when %r{(?:\A|/)res/|(?:\A|/)resources\.(arsc|pb)\z} then 'resources'
  else 'other'
  end
end

def summarize(path)
  files = entries(path)
  raise "No ZIP entries: #{path}" if files.empty?
  {
    file: File.basename(path), sha256: Digest::SHA256.file(path).hexdigest,
    bytes: File.size(path),
    zip_overhead_bytes: File.size(path) - files.sum { |f| f[:compressed_bytes] },
    categories: files.group_by { |f| category(f[:name]) }.transform_values do |group|
      {compressed_bytes: group.sum { |f| f[:compressed_bytes] },
       unpacked_bytes: group.sum { |f| f[:unpacked_bytes] }, entries: group.size}
    end,
    largest_entries: files.sort_by { |f| -f[:compressed_bytes] }.first(30)
  }
end

if ARGV == ['--self-test']
  require 'tmpdir'
  Dir.mktmpdir do |dir|
    File.write("#{dir}/classes.dex", 'dex payload' * 100)
    File.write("#{dir}/asset with spaces.txt", 'asset')
    _, error, status = Open3.capture3('zip', '-q', 'sample.zip', 'classes.dex', 'asset with spaces.txt', chdir: dir)
    raise error unless status.success?
    report = summarize("#{dir}/sample.zip")
    raise 'DEX count/size incorrect' unless report.dig(:categories, 'dex', :unpacked_bytes) == 1100
    raise 'Spaced filenames lost' unless report[:largest_entries].any? { |e| e[:name] == 'asset with spaces.txt' }
    raise 'ZIP accounting incorrect' unless report[:categories].values.sum { |v| v[:compressed_bytes] } + report[:zip_overhead_bytes] == report[:bytes]
    raise 'AAB classification incorrect' unless category('base/dex/classes.dex') == 'dex' && category('base/lib/arm64-v8a/lib.so') == 'native' && category('base/resources.pb') == 'resources'
  end
  puts 'Release size ZIP accounting and APK/AAB classification checks passed'
else
  abort 'Usage: release-size.rb APK_OR_AAB [...]' if ARGV.empty?
  puts JSON.pretty_generate(ARGV.map { |path| summarize(path) })
end
