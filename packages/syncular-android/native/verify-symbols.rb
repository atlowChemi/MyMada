require 'digest'
require 'json'
require 'open3'

abort 'Usage: verify-symbols.rb PRIVATE ABI_ROOT [--record]' unless
  ARGV.size == 2 || (ARGV.size == 3 && ARGV.last == '--record')
private_dir, deploy, mode = ARGV
manifest = File.join(private_dir, 'manifest.json')
machines = {'arm64-v8a' => 'AArch64', 'armeabi-v7a' => 'ARM',
            'x86' => 'Intel 80386', 'x86_64' => 'Advanced Micro Devices X86-64'}
probes = {'libsyncular.so' => ['syncular_client_new', '.rs'],
          'libsyncular_jni.so' => ['Java_dev_mymada_syncular_Native_open', 'bridge.c']}

def llvm(tool, *args)
  output, status = Open3.capture2("llvm-#{tool}", *args)
  abort "llvm-#{tool} failed" unless status.success?
  output
end

expected = machines.keys.product(probes.keys).map { |abi, lib| "#{abi}/#{lib}" }.sort
[private_dir, deploy].each do |root|
  actual = Dir.glob('*/libsyncular*.so', base: root).sort
  abort "Unexpected ABI/library set in #{root}" unless actual == expected
end

records = {}
expected.each do |path|
  abi, lib = path.split('/')
  full = File.join(private_dir, path)
  stripped = File.join(deploy, path)
  ids = [full, stripped].map do |file|
    elf = llvm('readelf', '-hnSW', file)
    abort "Wrong machine: #{path}" unless elf[/Machine:\s+(.+)$/, 1] == machines.fetch(abi)
    ids = elf.scan(/Build ID: (\S+)/).flatten
    abort "Missing or ambiguous ID: #{path}" unless ids.size == 1 && ids.first.match?(/\A[0-9a-f]{40}\z/)
    if file == full
      abort "Missing symbols: #{path}" unless elf.include?('.symtab ') && elf.include?('.debug_line ')
    elsif elf.match?(/\.(?:symtab |debug_|zdebug_|gnu_debugdata)/)
      abort "Unstripped deployment: #{path}"
    end
    ids.first
  end
  abort "Build ID mismatch: #{path}" unless ids.first == ids.last
  symbol, source = probes.fetch(lib)
  entry = llvm('nm', '-D', '--defined-only', stripped).lines.find { |line| line.split.last == symbol }
  abort "Missing #{symbol}: #{path}" unless entry
  # ARM Thumb function pointers can have bit zero set.
  address = entry.split.first.hex
  address &= ~1 if abi == 'armeabi-v7a'
  lines = llvm('addr2line', '-i', '-e', full, "0x#{address.to_s(16)}")
  abort "No source line for #{symbol}: #{path}" unless lines.match?(/#{Regexp.escape(source)}:[1-9]\d*\b/)
  records[path] = {'id' => ids.first, 'private' => Digest::SHA256.file(full).hexdigest,
                   'deployed' => Digest::SHA256.file(stripped).hexdigest}
end
if mode
  File.open(manifest, 'wx', 0600) { |f| f.puts JSON.pretty_generate(records) }
else
  abort 'Symbol manifest mismatch' unless JSON.parse(File.read(manifest)) == records
end
puts "Verified #{records.size} Syncular pairs and source lines"
