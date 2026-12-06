#!/usr/bin/env ruby
require 'json'
require 'open3'
require 'yaml'

# Shared with the full-inventory checker; method-specific exclusions do not
# exclude the rest of a class.
def assigned?(job, test)
  klass = test.split('#').first
  excluded = job.fetch('exclude', '').split(',')
  return false if excluded.include?(klass) || excluded.include?(test)
  job.fetch('tests', '').split(',').any? { |selector| selector == klass || selector == test } ||
    job.fetch('packages', '').split(',').any? { |package| klass.start_with?(package + '.') }
end

BASELINE = %w[platform-alone].freeze
DOMAIN_LANES = {
  'oxygen' => /\A(oxygen-ui|oxygen-hebrew)\z/,
  # ScoreChoice/ScoreInfoCard serve Apgar and Glasgow; navigation also opens Apgar.
  'scores' => /\A(scores-ui|pulse-ui|pulse-audio-compatibility|navigation-and-compatibility)\z/,
  'pulse' => /\A(pulse-ui|pulse-audio-compatibility|navigation-and-compatibility)\z/,
  'vitals' => /\A(legacy-ui|vitals-.*|integrations-dispatch)\z/,
  'dictionary' => /\A(dictionary-and-helpers|legacy-ui|integrations-dispatch|settings-and-history|navigation-and-compatibility)\z/,
  # MedicalLocalAcceptanceTest also consumes DictionaryModel and VitalsScreen.
  'tools' => /\A(legacy-ui|legacy-settings|scores-ui|pulse-ui|pulse-audio-compatibility|dictionary-and-helpers|vitals-.*|home-.*|integrations-dispatch|settings-.*)\z/,
  'documents' => /\Adocument-policy-fixtures\z/,
  'home' => /\A(home-.*|integrations-activation|chat-theme-alone|document-policy-fixtures)\z/,
  # Call delivery and audio share settings, permissions, overlays and entry points.
  'calls' => /\A(call-|listener-|monitor-|overlay-|notification-|detection-|metronome-|audio-|sound-|external-|platform-after-|home-|integrations-|chat-|widget-|startup-|settings-|legacy-settings|navigation-and-compatibility)/
}.freeze

# Verified activity consumers, including tests which use an activity as a host.
# Case names select every canonical API/font/image variant, never just one job.
HOST_LANES = {
  'HomePage' => %w[metronome-notifications-granted metronome-notifications-denied
    settings-history home-about integrations-platform integrations-activation
    integrations-hebrew settings-and-history legacy-settings navigation-and-compatibility home-and-integrations
    platform-alone platform-after-metronome],
  'InfoActivityKt' => %w[integrations-hebrew listener-native listener-rn listener-both
    home-about integrations-activation
    monitor-lifecycle overlay-allowed overlay-denied notification-grant notification-deny
    notification-dismiss notification-settings listener-settings-route detection-permission-cancel
    home-and-integrations],
  'PrivacyActivity' => %w[integrations-hebrew home-and-integrations home-about integrations-activation document-policy-fixtures],
  'UtillitiesAndTools' => %w[metronome-call-visuals metronome-notifications-granted
    home-about integrations-activation
    metronome-notifications-denied integrations-hebrew oxygen-hebrew metronome-permission-grant
    metronome-permission-deny settings-and-history legacy-settings settings-history settings-recovery navigation-and-compatibility legacy-ui scores-ui oxygen-ui pulse-ui pulse-audio-compatibility dictionary-and-helpers
    home-and-integrations document-policy-fixtures platform-alone platform-after-metronome
    audio-and-notification vitals-alone vitals-aosp vitals-google-4k widget-reinstall],
  'SettingsPage' => %w[integrations-hebrew settings-and-history legacy-settings settings-history settings-recovery navigation-and-compatibility
    home-about integrations-dispatch-hebrew integrations-dispatch integrations-activation
    sound-settings home-and-integrations document-policy-fixtures platform-alone platform-after-metronome],
  'MokedPage' => %w[integrations-dispatch-hebrew integrations-dispatch integrations-activation navigation-and-compatibility call-regressions],
  'contactChatActivity' => %w[integrations-activation integrations-legacy-input integrations-platform integrations-chat-hebrew integrations-chat navigation-and-compatibility home-and-integrations chat-theme-alone],
  'codeRequest' => %w[integrations-platform integrations-hebrew integrations-activation integrations-dispatch-hebrew integrations-dispatch]
}.freeze
SOURCE_HOSTS = {
  'HomePage.kt' => %w[HomePage],
  'home/HomeContent.kt' => %w[HomePage],
  'InfoActivityKt.kt' => %w[InfoActivityKt],
  'about/AboutScreen.kt' => %w[InfoActivityKt],
  'privacy/PrivacyActivity.kt' => %w[PrivacyActivity],
  'UtillitiesAndTools.kt' => %w[UtillitiesAndTools],
  'SettingsPage.kt' => %w[SettingsPage],
  'tools/ToolsWindow.kt' => %w[UtillitiesAndTools SettingsPage],
  'MokedPage.kt' => %w[MokedPage],
  'contactChatActivity.kt' => %w[contactChatActivity],
  'codeRequest.kt' => %w[codeRequest],
  # Include the native-menu observers and shared actions introduced by #224/#225.
  'settings/DetectionStateEffect.kt' => HOST_LANES.keys,
  'ui/ScreenToolbar.kt' => %w[HomePage InfoActivityKt PrivacyActivity UtillitiesAndTools SettingsPage MokedPage]
}.freeze
HELPER_TESTS = {
  'LocalizedComposeTestActivity.kt' => %w[integrations.IntegrationFieldErrorTest integrations.ChatDialogGeometryTest],
  'integrations/NativeDetectionAssertions.kt' => %w[integrations.ChatIntegrationTest integrations.ActivationIntegrationTest]
}.freeze

def test_lanes(lanes, klass)
  lanes.select do |lane|
    assigned?(lane, klass) || lane.fetch('tests', '').split(',').any? { |test| test.start_with?(klass + '#') }
  end
end

def domain(path)
  return 'docs' if path.match?(%r{\A(?:docs/.*|[^/]+\.md|LICENSE(?:\.[^/]+)?)\z})
  return 'jvm-tests' if path.start_with?('app/src/test/')
  source = path[%r{\Aapp/src/(?:main|test)/java/atlow/chemi/mymada/(.+\.kt)\z}, 1]
  return nil unless source
  case source
  when %r{\A(?:oxygen/|fragments/OxyCalc\.kt\z)} then 'oxygen'
  when %r{\A(?:tools/(?:ScoreControls\.kt\z|apgar/|glasgow/)|fragments/(?:ApgarCalc|GlazgoCalc)\.kt\z)} then 'scores'
  when %r{\A(?:tools/pulse/|fragments/PulseCalc\.kt\z)} then 'pulse'
  when %r{\A(?:tools/vitals/|fragments/VitalsChecker\.kt\z)} then 'vitals'
  when %r{\A(?:dictionary/|fragments/DictionaryAdmin\.kt\z)} then 'dictionary'
  when %r{\A(?:contractions/|fragments/ContracTimer\.kt\z)} then 'tools'
  when %r{\A(?:documents/|privacy/|PrivacyActivity\.kt\z)} then 'documents'
  when %r{\Aabout/} then 'home'
  when %r{\A(?:home/|integrations/|calls/|permissions/|recieversAndServices/|NotificationService\.kt\z|classes/(?:AudioGenerator|Metronome)\.kt\z|fragments/MetroActivity\.kt\z)} then 'calls'
  end
end

def select_lanes(lanes, paths, full_reason: nil)
  return [lanes, full_reason] if full_reason
  uncovered = lanes.find do |lane|
    !BASELINE.include?(lane.fetch('case')) &&
      DOMAIN_LANES.values.none? { |pattern| lane.fetch('case').match?(pattern) }
  end
  return [lanes, "Unmapped lane #{uncovered.fetch('case')}: full coverage"] if uncovered
  return [lanes, 'Empty or unavailable diff: full coverage'] if paths.nil? || paths.empty?
  selected = []
  consumers = []
  code_changed = false
  paths.each do |path|
    next if %w[docs jvm-tests].include?(domain(path))
    code_changed = true
    klass = path[%r{\Aapp/src/androidTest/java/(.+Test)\.kt\z}, 1]&.tr('/', '.')
    source = path[%r{\Aapp/src/main/java/atlow/chemi/mymada/(.+)\z}, 1]
    helper = path[%r{\Aapp/src/androidTest/java/atlow/chemi/mymada/(.+)\z}, 1]
    helper ||= 'LocalizedComposeTestActivity.kt' if path == 'app/src/debug/java/atlow/chemi/mymada/LocalizedComposeTestActivity.kt'
    if klass
      owners = test_lanes(lanes, klass)
      return [lanes, "Unassigned test #{path}: full coverage"] if owners.empty?
      selected.concat(owners)
    elsif (tests = HELPER_TESTS[helper])
      tests.each do |test|
        owners = test_lanes(lanes, "atlow.chemi.mymada.#{test}")
        return [lanes, "Unassigned helper consumer #{test}: full coverage"] if owners.empty?
        selected.concat(owners)
      end
      consumers.concat(tests)
    elsif (hosts = SOURCE_HOSTS[source])
      cases = hosts.flat_map { |host| HOST_LANES.fetch(host) }.uniq
      return [lanes, "Missing mapped consumer lane for #{path}: full coverage"] unless
        (cases - lanes.map { |lane| lane.fetch('case') }).empty?
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(hosts)
    elsif (pattern = DOMAIN_LANES[domain(path)])
      selected.concat(lanes.select { |lane| lane.fetch('case').match?(pattern) })
    else
      return [lanes, "Shared or unrecognized path #{path}: full coverage"]
    end
  end
  return [[], 'Documentation/JVM-test-only: emulator lanes omitted; build/JVM/lint still required'] unless code_changed
  selected.concat(lanes.select { |lane| BASELINE.include?(lane.fetch('case')) })
  reason = 'Affected features plus API24/API37 platform smoke'
  reason += "; verified consumers: #{consumers.uniq.join(', ')}" unless consumers.empty?
  [lanes.select { |lane| selected.include?(lane) }, reason]
end

def event_diff(event_name, event, directory = '.')
  case event_name
  when 'pull_request'
    base = event.fetch('pull_request').fetch('base').fetch('sha')
    head = event.fetch('pull_request').fetch('head').fetch('sha')
    [base, head, changed_paths(base, head, directory)]
  when 'push'
    base, head = event.fetch('before'), event.fetch('after')
    raise 'Missing or invalid push SHA' unless [base, head].all? { |sha| sha.to_s.match?(/\A[0-9a-f]{40,64}\z/) }
    # A force-push must not silently ignore changes removed from the old branch.
    raise 'Non-fast-forward or unavailable push base' unless
      system('git', '-C', directory, 'merge-base', '--is-ancestor', base, head, out: File::NULL, err: File::NULL)
    [base, head, changed_paths(base, head, directory)]
  else
    raise "Unsupported diff event: #{event_name}"
  end
end

def changed_paths(base, head, directory = '.')
  raise 'Missing or invalid commit SHA' unless [base, head].all? { |sha| sha.to_s.match?(/\A[0-9a-f]{40,64}\z/) }
  common, error, status = Open3.capture3('git', '-C', directory, 'merge-base', base, head)
  raise "Merge base unavailable: #{error}" unless status.success?
  # Report both old and new paths for renames, and retain deleted paths.
  paths, error, status = Open3.capture3('git', '-C', directory, 'diff', '--name-only', '--no-renames', '-z', common.strip, head, '--')
  raise "Diff unavailable: #{error}" unless status.success?
  paths.split("\0")
end

def requested_lanes(lanes, request, event:, cache_only:, source_sha:)
  raise 'Targeted selection requires workflow_dispatch' unless event == 'workflow_dispatch'
  raise 'Targeted selection cannot be cache-only' if cache_only == 'true'
  unless source_sha.empty? || source_sha.match?(/\A[0-9a-f]{40}\z/)
    raise 'source_sha must be a full 40-character commit SHA'
  end
  names = request.split(',', -1).map(&:strip)
  raise 'Specify unique, nonempty lane names' if names.empty? || names.any?(&:empty?) || names.uniq != names
  selected = names.map do |name|
    lanes.find { |lane| "api#{lane.fetch('api')}/#{lane.fetch('case')}" == name } ||
      raise("Unknown canonical lane: #{name}")
  end
  selected
end

def self_test(lanes)
  require 'tmpdir'
  check = ->(condition, label) { raise label unless condition }
  request = 'api24/settings-and-history,api37/metronome-call-visuals'
  options = {event: 'workflow_dispatch', cache_only: 'false', source_sha: 'a' * 40}
  chosen = requested_lanes(lanes, request, **options)
  check.call(chosen.size == 2 && chosen.map { |lane| lane['api'] } == [24, 37], 'Exact targeted selection')
  [
    [request, options.merge(event: 'pull_request')],
    [request, options.merge(cache_only: 'true')],
    [request, options.merge(source_sha: 'master')],
    ['', options], ['api24/missing', options],
    ['api24/settings-and-history,', options],
    ['api24/settings-and-history,api24/settings-and-history', options]
  ].each do |value, settings|
    rejected = false
    begin
      requested_lanes(lanes, value, **settings)
    rescue RuntimeError
      rejected = true
    end
    check.call(rejected, "Invalid targeted selection accepted: #{value}, #{settings}")
  end
  main = 'app/src/main/java/atlow/chemi/mymada/'
  android_test = 'app/src/androidTest/java/atlow/chemi/mymada/'
  score_paths = %w[tools/ScoreControls.kt tools/apgar/ApgarScreen.kt tools/glasgow/GlasgowScreen.kt]
  scores, = select_lanes(lanes, score_paths.map { |path| main + path } +
    %w[tools/apgar/ApgarScreenTest.kt tools/glasgow/GlasgowScreenTest.kt].map { |path| android_test + path })
  expected_scores = lanes.select { |lane| %w[scores-ui pulse-ui pulse-audio-compatibility navigation-and-compatibility platform-alone].include?(lane['case']) }
  check.call(scores == expected_scores, 'Score slice must retain both APIs, calculator and navigation coverage')
  score_paths.each do |path|
    check.call(select_lanes(lanes, [main + path]).first == expected_scores, "Missing score consumer mapping: #{path}")
  end
  %w[tools.apgar.ApgarScreenTest tools.glasgow.GlasgowScreenTest tools.pulse.PulseScreenTest ToolsBackNavigationTest].each do |test|
    owners = test_lanes(lanes, "atlow.chemi.mymada.#{test}")
    check.call(!owners.empty? && (owners - scores).empty?, "Score consumer lost: #{test}")
  end
  check.call(select_lanes(lanes, [main + 'tools/UnknownControls.kt']).first == lanes, 'Unknown shared controls must retain full fallback')
  %w[legacy-settings integrations-legacy-input integrations-platform home-and-integrations navigation-and-compatibility].each do |name|
    lane = lanes.find { |job| job['api'] == 24 && job['case'] == name }
    check.call(lane && !lane.key?('packages'), "#{name} must use reviewed legacy contracts, not whole packages")
  end
  navigation = lanes.find { |job| job['api'] == 24 && job['case'] == 'navigation-and-compatibility' }
  check.call(!assigned?(navigation, 'atlow.chemi.mymada.ToolsBackNavigationTest#systemEdgeGestureClosesDrawerBeforeLeaving'),
    'API24 must not claim the API29+ edge-gesture early return as coverage')
  %w[settings.ContractionHistoryTest settings.ContractionStoreTest settings.ContractionNavigationTest settings.ContractionRecoveryTest].each do |test|
    primary = test_lanes(lanes, "atlow.chemi.mymada.#{test}").select { |job| job['api'] == 37 }
    check.call(primary.length == 1 && %w[settings-history settings-recovery].include?(primary.first['case']),
      "History/recovery must have one separate primary batch: #{test}")
  end
  %w[tools/vitals/VitalsScreen.kt dictionary/DictionaryModel.kt].each do |path|
    check.call(select_lanes(lanes, [main + path]).first.any? { |job| job['case'] == 'integrations-dispatch' },
      "Medical integration consumer lost after batch split: #{path}")
  end
  check.call(select_lanes(lanes, [main + 'tools/ScoreControls.kt', '.github/scripts/select-android-lanes.rb']).first == lanes,
    'Mapping edits themselves must retain global coverage')
  # Real diffs from #221/#222/#224/#225, independent of those branches existing.
  slices = {
    221 => %w[InfoActivityKt.kt home/HomeContent.kt privacy/PrivacyActivity.kt settings/DetectionStateEffect.kt],
    222 => %w[MokedPage.kt settings/DetectionStateEffect.kt tools/ToolsWindow.kt],
    224 => %w[codeRequest.kt contactChatActivity.kt],
    225 => %w[MokedPage.kt home/HomeContent.kt tools/ToolsWindow.kt ui/ScreenToolbar.kt]
  }
  selections = slices.to_h do |number, files|
    paths = files.map { |file| main + file } + ['docs/TESTING.md']
    if number == 224
      paths += %w[ActivationIntegrationTest ChatIntegrationTest NativeDetectionAssertions].map do |name|
        android_test + "integrations/#{name}.kt"
      end
    end
    chosen, = select_lanes(lanes, paths)
    check.call(chosen.size < lanes.size, "##{number} must not select unrelated lanes")
    check.call(chosen.select { |lane| lane['case'] == 'platform-alone' }.map { |lane| lane['api'] }.sort == [24, 37],
      "##{number} lost API24/API37 compatibility baseline")
    [number, chosen]
  end
  check.call(selections[224].map { |lane| lane['case'] }.uniq.sort ==
    %w[chat-theme-alone home-and-integrations integrations-hebrew integrations-activation integrations-legacy-input integrations-platform integrations-chat-hebrew integrations-chat integrations-dispatch-hebrew integrations-dispatch navigation-and-compatibility platform-alone].sort,
    'Native menus must cover EN/HE, navigation, theme and compatibility without unrelated emulators')
  %w[monitor-lifecycle listener-settings-route detection-permission-cancel notification-grant
    notification-deny notification-dismiss notification-settings settings-and-history
    metronome-call-visuals document-policy-fixtures scores-ui].each do |name|
    [221, 222, 225].each do |number|
      check.call(selections[number].include?(lanes.find { |lane| lane['case'] == name }),
        "##{number} lost lifecycle/permission/host coverage: #{name}")
    end
  end
  helper = android_test + 'integrations/NativeDetectionAssertions.kt'
  helper_lanes, helper_reason = select_lanes(lanes, [helper])
  check.call(helper_lanes.map { |lane| lane['case'] }.uniq.sort ==
    %w[integrations-activation integrations-legacy-input integrations-platform integrations-hebrew integrations-chat-hebrew integrations-chat platform-alone].sort, 'Shared helper lost either localized consumer')
  check.call(helper_reason.include?('ChatIntegrationTest') && helper_reason.include?('ActivationIntegrationTest'),
    'Shared helper causes must name both consumers')
  mixed_shared, = select_lanes(lanes, [helper, main + 'privacy/PrivacyActivity.kt'])
  check.call((helper_lanes - mixed_shared).empty? &&
    mixed_shared.count { |lane| lane['case'] == 'document-policy-fixtures' } == 2, 'Mixed shared changes must union coverage')
  check.call(select_lanes(lanes, [helper, 'app/src/main/res/values/styles.xml']).first == lanes,
    'Known helper must not hide a global change')
  check.call(select_lanes(lanes, [android_test + 'integrations/UnknownAssertions.kt']).first == lanes,
    'Unknown helpers must retain full fallback')
  host_path = 'app/src/debug/java/atlow/chemi/mymada/LocalizedComposeTestActivity.kt'
  host_lanes, = select_lanes(lanes, [host_path])
  check.call(host_lanes.map { |lane| lane['case'] }.uniq.sort ==
    %w[integrations-legacy-input integrations-chat chat-theme-alone platform-alone].sort,
    'Localized Compose host must select both verified consumers')
  Dir.glob("#{android_test}**/*Test.kt").each do |file|
    next unless File.read(file).include?('LocalizedComposeTestActivity')
    consumer = file.delete_prefix(android_test).delete_suffix('.kt').tr('/', '.')
    check.call(HELPER_TESTS.fetch('LocalizedComposeTestActivity.kt').include?(consumer),
      "Unmapped localized Compose host consumer: #{consumer}")
  end
  without_integrations = lanes.reject { |lane| lane['case'].start_with?('integrations-') }
  check.call(select_lanes(without_integrations, [helper]).first == without_integrations,
    'Missing helper owners must retain full fallback')

  # Keep the verified mapping honest as callers and instrumentation evolve.
  HOST_LANES.each do |host, cases|
    Dir.glob("#{android_test}**/*Test.kt").each do |file|
      next unless File.read(file).match?(/\b#{Regexp.escape(host)}\b/)
      klass = file.delete_prefix('app/src/androidTest/java/').delete_suffix('.kt').tr('/', '.')
      test_lanes(lanes, klass).each do |lane|
        check.call(cases.include?(lane.fetch('case')), "Unmapped #{host} consumer: #{file} in #{lane['case']}")
      end
    end
  end
  {
    'DetectionStateEffect' => ['settings/DetectionStateEffect.kt',
      %w[InfoActivityKt.kt home/HomeContent.kt privacy/PrivacyActivity.kt MokedPage.kt
        tools/ToolsWindow.kt contactChatActivity.kt codeRequest.kt]],
    'DetectionActions' => ['ui/ScreenToolbar.kt', %w[home/HomeContent.kt tools/ToolsWindow.kt MokedPage.kt]],
    'ScreenToolbar' => ['ui/ScreenToolbar.kt', %w[about/AboutScreen.kt privacy/PrivacyActivity.kt]],
    'ToolsWindow' => ['tools/ToolsWindow.kt', %w[SettingsPage.kt UtillitiesAndTools.kt]],
    'ScoreChoice' => ['tools/ScoreControls.kt', %w[tools/apgar/ApgarScreen.kt tools/glasgow/GlasgowScreen.kt]],
    'ScoreInfoCard' => ['tools/ScoreControls.kt', %w[tools/apgar/ApgarScreen.kt tools/glasgow/GlasgowScreen.kt]]
  }.each do |symbol, (definition, callers)|
    Dir.glob("#{main}**/*.kt").each do |file|
      relative = file.delete_prefix(main)
      next if relative == definition || !File.read(file).match?(/\b#{symbol}\s*\(/)
      check.call(callers.include?(relative), "Unmapped #{symbol} caller: #{relative}")
    end
  end
  Dir.glob("#{android_test}**/*Test.kt").each do |file|
    next unless File.read(file).include?('assertNativeDetectionUpdates(')
    consumer = file.delete_prefix(android_test).delete_suffix('.kt').tr('/', '.')
    check.call(HELPER_TESTS.fetch('integrations/NativeDetectionAssertions.kt').include?(consumer),
      "Unmapped native-menu helper consumer: #{consumer}")
  end
  oxygen, = select_lanes(lanes, [main + 'oxygen/OxygenCalculation.kt'])
  check.call(oxygen.size < lanes.size, 'Feature changes must reduce lanes')
  check.call(oxygen.any? { |lane| lane['case'] == 'oxygen-hebrew' }, 'Hebrew variant lost')
  BASELINE.each { |name| check.call(oxygen.any? { |lane| lane['case'] == name }, "Baseline lost: #{name}") }
  check.call(oxygen.select { |lane| lane['case'] == 'platform-alone' }.map { |lane| lane['api'] }.sort == [24, 37], 'Smoke must run on both APIs')
  %w[navigation-and-compatibility settings-and-history startup-upgrade widget-reinstall].each do |name|
    check.call(oxygen.none? { |lane| lane['case'] == name }, "Unrelated expensive lane selected: #{name}")
  end
  check.call(oxygen.map { |lane| lane['api'] }.uniq.sort == [24, 37], 'API variants lost')
  calls, = select_lanes(lanes, [main + 'recieversAndServices/GrobootRec.kt'])
  %w[notification-grant notification-deny notification-dismiss notification-settings listener-native listener-rn listener-both overlay-allowed overlay-denied external-audio].each do |name|
    check.call(calls.any? { |lane| lane['case'] == name }, "Call variant lost: #{name}")
  end
  vitals, = select_lanes(lanes, [main + 'tools/vitals/VitalsScreen.kt'])
  %w[vitals-alone vitals-aosp vitals-google-4k].each do |name|
    check.call(vitals.any? { |lane| lane['case'] == name }, "Image variant lost: #{name}")
  end
  check.call(vitals.any? { |lane| lane['case'] == 'integrations-dispatch' }, 'Medical integration consumer lost')
  docs, = select_lanes(lanes, ['docs/TESTING.md', 'README.md'])
  check.call(docs.empty?, 'Docs-only must omit emulators')
  unit = 'app/src/test/java/atlow/chemi/mymada/tools/apgar/ApgarScoreTest.kt'
  check.call(select_lanes(lanes, [unit]).first.empty?, 'JVM-test-only changes must not boot Android')
  check.call(select_lanes(lanes, [unit, main + 'oxygen/OxygenScreen.kt']).first == oxygen,
    'Unit tests must not hide an affected UI change')
  check.call(oxygen.map { |lane| [lane['api'], lane['case']] }.sort ==
    [[24, 'platform-alone'], [37, 'oxygen-hebrew'], [37, 'oxygen-ui'], [37, 'platform-alone']],
    'Oxygen must use primary EN/HE batches, without legacy functional duplication')
  legacy = lanes.find { |lane| lane['case'] == 'legacy-ui' }
  check.call(legacy && legacy['api'] == 24 && legacy.fetch('tests').split(',').sort ==
    %w[atlow.chemi.mymada.helpers.SharedHelpersTest#xmlConstructorsStaticBridgesAndLockedDrawerRetainBehavior
       atlow.chemi.mymada.tools.vitals.VitalsScreenTest#captionAndTintMetrics].sort,
    'Legacy UI batch must contain only reviewed compatibility methods')
  %w[vitals-aosp vitals-google-4k].each do |name|
    check.call(lanes.find { |lane| lane['case'] == name }.fetch('tests') ==
      'atlow.chemi.mymada.tools.vitals.VitalsScreenTest#captionAndTintMetrics',
      "#{name} must probe metrics, not duplicate functional UI")
  end
  mixed, = select_lanes(lanes, ['README.md', main + 'oxygen/OxygenScreen.kt'])
  check.call(mixed == oxygen, 'Docs must not hide code changes')
  %w[app/build.gradle .github/android-lanes.yml .github/scripts/emulator-smoke.sh app/src/main/AndroidManifest.xml app/src/main/res/values/strings.xml unknown.txt].each do |path|
    check.call(select_lanes(lanes, [path]).first == lanes, "Unsafe fallback: #{path}")
  end
  check.call(select_lanes(lanes, []).first == lanes, 'Empty diff must run full coverage')
  check.call(select_lanes(lanes, nil).first == lanes, 'Missing diff must run full coverage')
  check.call(select_lanes(lanes, ['README.md'], full_reason: 'manual').first == lanes, 'Manual full override')
  test = 'app/src/androidTest/java/atlow/chemi/mymada/calls/NotificationPermissionTest.kt'
  check.call(select_lanes(lanes, [test]).first.count { |lane| lane['case'].start_with?('notification-') } == 4, 'Method-selected test variants lost')
  unknown = 'app/src/androidTest/java/atlow/chemi/mymada/NewTest.kt'
  check.call(select_lanes(lanes, [unknown]).first == lanes, 'Unassigned test must run full coverage')
  expanded = lanes + [{'api' => 37, 'case' => 'new-unmapped-lane'}]
  check.call(select_lanes(expanded, [main + 'oxygen/OxygenScreen.kt']).first == expanded, 'New lanes must not silently disappear')

  check.call(select_lanes(lanes, [main + 'oxygen/OxygenScreen.kt', 'app/src/main/AndroidManifest.xml']).first == lanes,
    'Mixed global and feature changes must retain full fallback')

  Dir.mktmpdir('lane-diff') do |dir|
    git = lambda do |*args|
      out, err, status = Open3.capture3('git', '-C', dir, '-c', 'user.name=CI test', '-c', 'user.email=ci@example.invalid', *args)
      raise err unless status.success?
      out.strip
    end
    git.call('init', '-q')
    File.write(File.join(dir, 'old name.kt'), 'fixture')
    git.call('add', '.')
    git.call('commit', '-qm', 'base')
    base = git.call('rev-parse', 'HEAD')
    File.rename(File.join(dir, 'old name.kt'), File.join(dir, 'new name.kt'))
    git.call('add', '-A')
    git.call('commit', '-qm', 'rename')
    head = git.call('rev-parse', 'HEAD')
    check.call(changed_paths(base, head, dir).sort == ['new name.kt', 'old name.kt'], 'Rename paths lost')
    event = {'before' => base, 'after' => head}
    check.call(event_diff('push', event, dir) == [base, head, changed_paths(base, head, dir)],
      'Master push must compare its previous commit, not always run full coverage')
    [base, '0' * 40, '--all'].each do |invalid|
      begin
        event_diff('push', {'before' => head, 'after' => invalid}, dir)
        raise 'Unsafe push accepted'
      rescue RuntimeError => error
        raise if error.message == 'Unsafe push accepted'
      end
    end
    git.call('checkout', '-qb', 'base-moved', base)
    File.write(File.join(dir, 'base-only.kt'), 'base change')
    git.call('add', '.')
    git.call('commit', '-qm', 'base moved')
    check.call(changed_paths(git.call('rev-parse', 'HEAD'), head, dir).sort == ['new name.kt', 'old name.kt'], 'PR merge-base comparison changed')
    pr_base = git.call('rev-parse', 'HEAD')
    pr = {'pull_request' => {'base' => {'sha' => pr_base}, 'head' => {'sha' => head}}}
    check.call(event_diff('pull_request', pr, dir).last.sort == ['new name.kt', 'old name.kt'],
      'Stack-parent PR event must retain merge-base semantics')
    # Exercise the actual CLI/report path with a push payload, not only its helper.
    File.symlink(File.expand_path('.github'), File.join(dir, '.github'))
    file = 'app/src/main/java/atlow/chemi/mymada/oxygen/OxygenScreen.kt'
    require 'fileutils'
    FileUtils.mkdir_p(File.dirname(File.join(dir, file)))
    File.write(File.join(dir, file), '// fixture')
    git.call('add', file)
    git.call('commit', '-qm', 'oxygen change')
    push_head = git.call('rev-parse', 'HEAD')
    payload = File.join(dir, 'event.json')
    File.write(payload, JSON.generate({'before' => pr_base, 'after' => push_head}))
    env = {'GITHUB_EVENT_NAME' => 'push', 'GITHUB_EVENT_PATH' => payload,
      'GITHUB_OUTPUT' => nil, 'GITHUB_STEP_SUMMARY' => nil}
    output, error, status = Open3.capture3(env, 'ruby', File.expand_path(__FILE__), chdir: dir)
    check.call(status.success?, "Push selector CLI failed: #{error}")
    report = JSON.parse(output)
    check.call(report.fetch('selected').sort == %w[api24/platform-alone api37/oxygen-hebrew api37/oxygen-ui api37/platform-alone],
      'Push CLI must report only affected primary batches and baseline')
    check.call(report.fetch('base') == pr_base && report.fetch('head') == push_head &&
      report.fetch('paths') == [file] && report.fetch('causes').first.fetch('lanes').sort == %w[api37/oxygen-hebrew api37/oxygen-ui],
      'Push report lost provenance or per-file causes')
  end

  gate = YAML.load_file('.github/workflows/android-build.yml').dig('jobs', 'required', 'steps', 0, 'run')
  [
    ['success', 'success', 'true', true], ['success', 'skipped', 'false', true],
    ['success', 'failure', 'true', false], ['failure', 'skipped', 'true', false],
    ['success', 'cancelled', 'true', false], ['success', 'skipped', 'true', false],
    ['cancelled', 'skipped', '', false], ['success', 'skipped', '', false]
  ].each do |build, emulator, has_lanes, expected|
    _, _, status = Open3.capture3({'BUILD_RESULT' => build, 'EMULATOR_RESULT' => emulator, 'HAS_LANES' => has_lanes}, 'bash', '-e', '-c', gate)
    check.call(status.success? == expected, "Required-check gate: #{[build, emulator, has_lanes]}")
  end
  puts "Affected-lane selection, git diff and required-check tests passed (#{lanes.size} canonical lanes)"
end

if $PROGRAM_NAME == __FILE__
  lanes = YAML.load_file('.github/android-lanes.yml').fetch('include')
  if ARGV == ['--self-test']
    self_test(lanes)
    exit
  end
  abort 'Usage: select-android-lanes.rb [--self-test|--paths|--full]' unless [[], ['--paths'], ['--full']].include?(ARGV)
  paths = nil
  base = head = nil
  full_reason = nil
  if ARGV == ['--paths']
    paths = STDIN.read.split("\0")
  elsif ARGV == ['--full'] || !%w[pull_request push].include?(ENV['GITHUB_EVENT_NAME'])
    full_reason = 'Full sweep (manual, weekly schedule or explicit --full)'
  else
    begin
      event = JSON.parse(File.read(ENV.fetch('GITHUB_EVENT_PATH')))
      base, head, paths = event_diff(ENV.fetch('GITHUB_EVENT_NAME'), event)
    rescue StandardError => error
      full_reason = "Cannot determine change diff: full coverage (#{error.message})"
    end
  end
  selected, reason = select_lanes(lanes, paths, full_reason: full_reason)
  if ENV['GITHUB_EVENT_NAME'] == 'workflow_dispatch' && ENV['CACHE_ONLY'] == 'true'
    selected = []
    reason = 'Explicit cache-only dispatch: not an instrumentation acceptance run'
  end
  request = ENV.fetch('TARGET_LANES', '')
  source_sha = ENV.fetch('SOURCE_SHA', '')
  if !request.empty? || !source_sha.empty?
    selected = requested_lanes(lanes, request, event: ENV['GITHUB_EVENT_NAME'],
      cache_only: ENV['CACHE_ONLY'], source_sha: source_sha)
    head = source_sha.empty? ? ENV['GITHUB_SHA'] : source_sha
    reason = 'Explicit targeted validation: omitted lanes are not passes; not the Android CI acceptance gate'
  end
  names = ->(items) { items.map { |lane| "api#{lane.fetch('api')}/#{lane.fetch('case')}" } }
  report = {base: base, head: head, reason: reason, paths: paths, selected: names.call(selected), omitted: names.call(lanes - selected)}
  report[:baseline] = names.call(selected.select { |lane| BASELINE.include?(lane.fetch('case')) })
  report[:causes] = (paths || []).map do |path|
    affected, why = select_lanes(lanes, [path])
    {
      path: path,
      reason: why,
      full: affected == lanes,
      lanes: names.call(affected.reject { |lane| BASELINE.include?(lane.fetch('case')) })
    }
  end
  File.write('lane-selection.json', JSON.pretty_generate(report) + "\n")
  puts JSON.pretty_generate(report)
  if ENV['GITHUB_OUTPUT']
    File.open(ENV.fetch('GITHUB_OUTPUT'), 'a') do |file|
      file.puts "matrix=#{JSON.generate({'include' => selected})}"
      file.puts "has_lanes=#{!selected.empty?}"
    end
  end
  if ENV['GITHUB_STEP_SUMMARY']
    File.open(ENV.fetch('GITHUB_STEP_SUMMARY'), 'a') do |file|
      file.puts "## Emulator lane selection\n\n#{selected.size}/#{lanes.size} lanes selected."
      # JSON quoting keeps filenames/reasons readable without treating them as markup.
      file.puts "\n```json\n#{JSON.pretty_generate(report)}\n```"
      file.puts "\nOmitted lanes are not test passes. Full coverage: dispatch Android build with cache_only=false."
    end
  end
end
