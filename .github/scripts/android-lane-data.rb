# Data only: never execute selector code from a comparison revision.
def read_feature(text, path)
  raise "Invalid feature path: #{path}" unless path.match?(%r{\A\.github/android-lanes/[a-z0-9-]+\.yml\z})
  stream = YAML.parse_stream(text)
  raise "Expected one document in #{path}" unless stream.children.size == 1
  stream.each do |node|
    next unless node.mapping?
    keys = node.children.each_slice(2).map { |key, _| key.value }
    raise "Duplicate YAML key in #{path}" unless keys.uniq == keys
  end
  data = YAML.safe_load(text)
  raise "Unknown section in #{path}" unless data.is_a?(Hash) && !data.empty? &&
    (data.keys - %w[include targets sources helpers checks references]).empty?
  data.each do |section, entries|
    if section == 'include'
      raise "Invalid inventory in #{path}" unless entries.is_a?(Array) && !entries.empty?
      next
    end
    raise "Invalid #{section} in #{path}" unless entries.is_a?(Hash)
    entries.each do |key, values|
      raise "Invalid #{section} #{key} in #{path}" unless key.is_a?(String) && !key.empty? &&
        values.is_a?(Array) && !values.empty? && values.uniq == values &&
        values.all? { |value| value.is_a?(String) && !value.empty? }
    end
  end
  data
end

def feature_map(features, section)
  features.values.each_with_object({}) do |feature, result|
    result.merge!(feature.fetch(section, {})) { |key| raise "Duplicate #{section} mapping: #{key}" }
  end
end

def lane_index(lanes)
  lanes.to_h do |lane|
    raise "Invalid lane: #{lane.inspect}" unless lane['case'].to_s.match?(/\A[a-z0-9-]+\z/) &&
      [24, 37].include?(lane['api']) && %w[image target font].all? { |key| !lane[key].to_s.empty? } &&
      %w[tests packages].one? { |key| lane[key].is_a?(String) && !lane[key].empty? }
    [lane.values_at('api', 'case'), lane]
  end.tap { |index| raise 'Empty or duplicate API/case inventory' if index.empty? || index.size != lanes.size }
end

# Assignment edits run the owning cases. Device, permission, setup, and lane
# identity changes still require the entire inventory. Include old consumers
# even when the source itself didn't change (e.g. a helper was reassigned).
def changed_cases(before, after, targets, lanes)
  cases = []
  old = before.fetch('include', [])
  current = after.fetch('include', [])
  if old != current
    return nil if old.empty? || current.empty?
    previous = lane_index(old)
    proposed = lane_index(current)
    return nil unless previous.keys.sort == proposed.keys.sort
    proposed.each do |key, lane|
      prior = previous.fetch(key)
      next if prior == lane
      return nil unless (prior.keys | lane.keys).all? { |k| %w[tests packages exclude].include?(k) || prior[k] == lane[k] }
      cases << lane.fetch('case')
    end
  end
  %w[targets sources helpers checks references].each do |section|
    left = before.fetch(section, {})
    right = after.fetch(section, {})
    (left.keys | right.keys).each do |key|
      next if left[key] == right[key]
      values = left.fetch(key, []) | right.fetch(key, [])
      case section
      when 'targets' then cases.concat(values)
      when 'sources' then values.each { |target| cases.concat(targets.fetch(target)) }
      when 'references'
        values.each { |file| SOURCE_HOSTS.fetch(file).each { |target| cases.concat(targets.fetch(target)) } }
      else
        values.each do |test|
          owners = test_lanes(lanes, "atlow.chemi.mymada.#{test}")
          return nil if owners.empty?
          cases.concat(owners.map { |lane| lane.fetch('case') })
        end
      end
    end
  end
  cases.uniq
end

def feature_changes(paths, base, head)
  files = paths.select { |path| FEATURES.key?(path) }
  return {} if files.empty? || !base || !head
  common, _, status = Open3.capture3('git', 'merge-base', base, head)
  return {} unless status.success?
  names, _, status = Open3.capture3('git', 'ls-tree', '-r', '--name-only', common.strip, '--', '.github/android-lanes')
  return {} unless status.success? && !names.empty?
  previous = names.lines.map(&:strip).to_h do |file|
    text, _, status = Open3.capture3('git', 'show', "#{common.strip}:#{file}")
    return {} unless status.success?
    [file, read_feature(text, file)]
  end
  # A newly explicit rule for an existing file must not silently replace its
  # former fallback. New files have no previous consumers to include.
  %w[sources helpers].each do |section|
    old = feature_map(previous, section)
    current = feature_map(FEATURES, section)
    return {} unless (old.keys - current.keys).empty?
    (current.keys - old.keys).each do |key|
      tree = section == 'sources' ? 'main' : 'androidTest'
      path = "apps/mymada/src/#{tree}/java/atlow/chemi/mymada/#{key}"
      existing, _, status = Open3.capture3('git', 'ls-tree', common.strip, '--', path)
      return {} unless status.success? && existing.empty?
    end
  end
  targets = feature_map(previous, 'targets').merge(HOST_LANES) { |_, old, current| old | current }
  files.to_h do |file|
    [file, changed_cases(previous.fetch(file, {}), FEATURES.fetch(file), targets, LANES)]
  end
rescue StandardError => error
  warn "Cannot verify prior lane data: #{error.message}"
  {} # Unrecognized paths force a full run.
end

def check_feature_data(lanes, main, android_test)
  lane_index(lanes)
  names = lanes.map { |lane| lane.fetch('case') }
  HOST_LANES.each do |target, cases|
    missing = cases - names
    raise "Unknown cases for #{target}: #{missing}" unless missing.empty?
  end
  tests = Dir["#{android_test}**/*Test.kt"].to_h do |file|
    [file.delete_prefix(android_test).delete_suffix('.kt').tr('/', '.'), File.read(file)]
  end
  owners = tests.keys.to_h { |test| [test, test_lanes(lanes, "atlow.chemi.mymada.#{test}")] }
  checks = feature_map(FEATURES, 'checks')
  raise 'Checks need mapped sources' unless (checks.keys - SOURCE_HOSTS.keys).empty?
  feature_map(FEATURES, 'references').each do |symbol, files|
    raise "Unmapped #{symbol} files" unless (files - SOURCE_HOSTS.keys).empty?
    Dir.glob("#{main}**/*.kt").each do |file|
      next unless File.read(file).match?(/\b#{Regexp.escape(symbol)}\s*\(/)
      raise "Unmapped #{symbol} caller: #{file}" unless files.include?(file.delete_prefix(main))
    end
  end
  # Verify direct references as well as the indirect consumers listed in checks.
  SOURCE_HOSTS.each do |source, targets|
    # Keep the pre-move alias for diffs spanning the native detection migration.
    raise "Unknown source: #{source}" unless File.file?(main + source) || source == 'privacy/PrivacyDetectionActivity.kt'
    cases = targets.flat_map { |target| HOST_LANES.fetch(target) }
    symbol = File.basename(source, '.kt')
    direct = tests.select { |_, code| code.match?(/\b#{Regexp.escape(symbol)}\b/) }.keys
    expected = lanes.select { |lane| cases.include?(lane['case']) || (lane['api'] == 37 && BASELINE.include?(lane['case'])) }
    raise "Shadowed mapping: #{source}" unless select_lanes(lanes, [main + source]).first == expected
    (direct | checks.fetch(source, [])).each do |test|
      groups = owners.fetch(test)
      raise "Unmapped #{source} consumer: #{test}" if groups.empty? || !(groups - expected).empty?
    end
  end
  HELPER_TESTS.each do |helper, consumers|
    raise "Unknown helper: #{helper}" unless File.file?(android_test + helper) ||
      File.file?(android_test.sub('/androidTest/', '/debug/') + helper)
    consumers.each { |test| raise "Unassigned #{helper} consumer: #{test}" if owners.fetch(test).empty? }
    symbol = File.basename(helper, '.kt')
    tests.each do |test, code|
      raise "Unmapped #{helper} consumer: #{test}" if code.match?(/\b#{Regexp.escape(symbol)}\b/) && !consumers.include?(test)
    end
  end
end
