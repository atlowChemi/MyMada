require 'digest'
require 'json'
require 'open3'

abort 'Expected PRIVATE, mymada|admin and at least one APK/AAB' unless
  ARGV.size >= 3 && %w[mymada admin].include?(ARGV[1])
private_dir = ARGV.shift
app = ARGV.shift
manifest = JSON.parse(File.read(File.join(private_dir, 'manifest.json')))
abis = %w[arm64-v8a armeabi-v7a x86 x86_64]
expected = abis.product(%w[libsyncular.so libsyncular_jni.so]).map { |pair| pair.join('/') }
abort 'Incomplete symbol manifest' unless manifest.keys.sort == expected.sort

ARGV.each do |archive|
  prefix = archive.end_with?('.aab') ? 'base/lib/' : 'lib/'
  names, status = Open3.capture2('unzip', '-Z1', archive)
  abort "Cannot list #{archive}" unless status.success?
  entries = names.lines.map(&:chomp)
  actual = entries.grep(%r{/libsyncular[^/]*\.so$})
  abort "Unexpected Syncular libraries: #{archive}" unless actual.sort == expected.map { |path| prefix + path }.sort
  manifest.each do |path, record|
    # Exact bytes bind the packaged build IDs to the already verified source lines.
    bytes, status = Open3.capture2('unzip', '-p', archive, prefix + path, binmode: true)
    abort "Mismatched #{path} in #{archive}" unless status.success? &&
      Digest::SHA256.hexdigest(bytes) == record.fetch('deployed')
  end
  handlers = entries.grep(%r{/libcrashlytics[^/]*\.so$})
  # The current BoM ships four runtime libraries per ABI, only in MyMada.
  runtime = %w[libcrashlytics.so libcrashlytics-common.so libcrashlytics-handler.so libcrashlytics-trampoline.so]
  required = app == 'mymada' ? abis.product(runtime).map { |abi, name| "#{prefix}#{abi}/#{name}" } : []
  abort "Unexpected Crashlytics NDK contents: #{archive}" unless handlers.sort == required.sort
  puts "Verified #{archive}: #{actual.size} matching libraries, #{handlers.size} Crashlytics libraries"
end
