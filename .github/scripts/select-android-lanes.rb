#!/usr/bin/env ruby
require 'json'
require 'open3'
require 'yaml'
require_relative 'android-shards'
require_relative 'component-ci'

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
  'sync' => /\A(integrations-platform|home-and-integrations|integrations-legacy-input|integrations-hebrew|navigation-and-compatibility|chat-theme-alone|admin-home)\z/,
  'oxygen' => /\A(tools-ui|oxygen-hebrew)\z/,
  # ScoreChoice/ScoreInfoCard serve Apgar and Glasgow; navigation also opens Apgar.
  'scores' => /\A(tools-ui|pulse-audio-compatibility|navigation-and-compatibility)\z/,
  'pulse' => /\A(tools-ui|pulse-audio-compatibility|navigation-and-compatibility)\z/,
  'vitals' => /\A(legacy-ui|vitals-.*|home-and-integrations)\z/,
  'shared-vitals' => /\A(legacy-ui|vitals-.*|home-and-integrations|admin-home)\z/,
  'dictionary' => /\A(tools-ui|legacy-ui|home-and-integrations|settings-and-history|navigation-and-compatibility)\z/,
  # MedicalLocalAcceptanceTest also consumes DictionaryModel and VitalsScreen.
  'tools' => /\A(legacy-ui|legacy-settings|tools-ui|pulse-audio-compatibility|vitals-.*|home-and-integrations|settings-and-history)\z/,
  'documents' => /\Adocument-policy-fixtures\z/,
  'home' => /\A(home-and-integrations|chat-theme-alone|document-policy-fixtures)\z/,
  # Shared home cards/layout: Home/ads/About tests and the Settings locale-return
  # flow which clicks Home's Tools tile. Primary platform smoke is added below.
  'home-ui' => /\A(shared-home-ui|home-and-integrations|settings-and-history|admin-home)\z/,
  'volunteer-backdrop' => /\A(home-and-integrations|integrations-hebrew|navigation-and-compatibility)\z/,
  'admin' => /\Aadmin-home\z/,
  'ui-tests' => /\Ashared-home-ui\z/
}.freeze

# Verified activity consumers, including tests which use an activity as a host.
# Case names select every canonical API/font/image variant, never just one job.
require_relative 'android-lane-data'
FEATURES = Dir['.github/android-lanes/*.yml'].sort.to_h { |file| [file, read_feature(File.read(file), file)] }
LANES = FEATURES.values.flat_map { |feature| feature.fetch('include', []) }
HOST_LANES = feature_map(FEATURES, 'targets')
SOURCE_HOSTS = feature_map(FEATURES, 'sources')
HELPER_TESTS = feature_map(FEATURES, 'helpers')

def test_lanes(lanes, klass)
  lanes.select do |lane|
    assigned?(lane, klass) || lane.fetch('tests', '').split(',').any? { |test| test.start_with?(klass + '#') }
  end
end

def domain(path)
  return 'home-backdrop' if %w[
    packages/ui-android/src/main/java/dev/mymada/ui/HomeBackdrop.kt
    apps/mymada/src/main/res/drawable/curve_toolbar_bg.xml
  ].include?(path)
  return 'volunteer-backdrop' if path == 'apps/mymada/src/main/java/atlow/chemi/mymada/integrations/VolunteerScreen.kt'
  return 'app-startup' if %w[
    apps/mymada/src/main/java/atlow/chemi/mymada/Applicatio.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/helpers/MyFirebaseMessagingService.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/helpers/PreferenceCommit.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/ChatSync.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/ChatContract.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/InputValidation.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/AccessRequestBackend.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/ActivationContract.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/DispatchContract.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/DispatchConfiguration.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/integrations/InstallationIdentity.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/sync/AppSync.kt
    apps/mymada/src/main/java/atlow/chemi/mymada/sync/ReplicaValues.kt
  ].include?(path)
  return 'send-icon' if %w[
    packages/ui-android/src/main/res/drawable/ic_send.xml
    apps/mymada/src/main/res/drawable/ic_send.xml
  ].include?(path)
  return 'back-icon' if %w[
    packages/ui-android/src/main/res/drawable/ic_back.xml
    apps/mymada/src/main/res/drawable/ic_back.xml
  ].include?(path)
  return 'messaging' if path == 'packages/common-android/src/main/java/dev/mymada/common/DeviceRegistration.kt'
  return 'shared-vitals' if path == 'packages/common-android/src/main/java/dev/mymada/common/VitalRange.kt'
  return 'jvm-tests' if path.start_with?('packages/common-android/src/test/')
  return 'jvm-tests' if path.start_with?('packages/ui-android/src/test/')
  return 'typography' if %w[
    packages/ui-android/src/main/java/dev/mymada/ui/MyMadaTheme.kt
    packages/ui-android/src/main/java/dev/mymada/ui/AppTypography.kt
    packages/ui-android/src/main/res/font/opensans_hebrew.ttf
    apps/mymada/src/main/res/font/opensans_hebrew.ttf
    apps/mymada/src/main/java/atlow/chemi/mymada/ui/AppTypography.kt
  ].include?(path)
  return 'admin' if path.start_with?('apps/admin/')
  return 'about-artwork' if %w[
    apps/mymada/src/main/res/drawable-nodpi/privacy_mask.png
    apps/mymada/src/main/res/drawable/ic_licenses.xml
  ].include?(path)
  return 'dictionary' if path == 'apps/mymada/src/main/assets/dictionary-sync-schema.json'
  return 'documents' if %w[apps/mymada/src/main/assets/document-links.json scripts/document-links.swift scripts/document-contents.json].include?(path)
  return 'dictionary' if path == 'apps/mymada/src/main/res/menu/search_menu.xml'
  return 'licenses' if path == 'packages/ui-android/src/main/java/dev/mymada/ui/LicenseButton.kt' ||
    path == 'packages/ui-android/src/main/assets/licenses/Open Sans Hebrew.txt'
  return 'shared-labels' if %w[
    packages/ui-android/src/main/res/values/strings.xml
    packages/ui-android/src/main/res/values-en/strings.xml
  ].include?(path)
  return 'shared-search' if %w[
    apps/mymada/src/main/res/drawable/ic_add.xml
    apps/mymada/src/main/res/drawable/ic_search.xml
    packages/ui-android/src/main/res/drawable/ic_add.xml
    packages/ui-android/src/main/res/drawable/ic_search.xml
    packages/ui-android/src/main/java/dev/mymada/ui/SearchTopBar.kt
    packages/ui-android/src/main/res/drawable/ic_search_close.xml
  ].include?(path)
  return 'home-ui' if %w[
    packages/ui-android/src/main/res/font/opensans_hebrew_bold.ttf
    packages/ui-android/src/main/res/drawable/home_next.xml
    packages/ui-android/src/main/java/dev/mymada/ui/HomeActions.kt
    packages/ui-android/src/main/java/dev/mymada/ui/HomeLayout.kt
    packages/ui-android/src/main/java/dev/mymada/ui/AppControls.kt
  ].include?(path)
  return 'shared-code-picker' if %w[
    packages/ui-android/src/main/java/dev/mymada/ui/CodePicker.kt
    packages/ui-android/src/main/java/dev/mymada/ui/MedicalCatalog.kt
  ].include?(path)
  return 'sync' if path == 'packages/ui-android/src/main/java/dev/mymada/ui/ChatMessage.kt'
  return 'ui-tests' if path.start_with?('packages/ui-android/src/androidTest/')
  return 'backend' if path.start_with?('services/backend/', 'services/notifications/', 'services/dictionary-ai/', 'services/alerts/', 'packages/db/', 'packages/common/', 'packages/notification-types/') ||
    %w[package.json pnpm-lock.yaml pnpm-workspace.yaml .nvmrc .oxfmtrc.json .oxlintrc.json scripts/lint-rules.mjs .github/workflows/backend.yml
       .github/workflows/notifications.yml .github/workflows/dictionary-ai.yml .github/workflows/alerts.yml].include?(path)
  return 'sync' if path.start_with?('packages/syncular-android/', 'apps/mymada/src/main/java/atlow/chemi/mymada/sync/') ||
    path == '.github/workflows/syncular-android.yml'
  return 'public-assets' if path.start_with?('public-assets/', 'protected-assets/') ||
    %w[.github/workflows/assets.yml .github/workflows/public-assets.yml].include?(path)
  return 'docs' if path.match?(%r{\A(?:docs/.*|[^/]+\.md|LICENSE(?:\.[^/]+)?)\z})
  return 'jvm-tests' if path.start_with?('apps/mymada/src/test/')
  source = path[%r{\Aapps/mymada/src/(?:main|test)/java/atlow/chemi/mymada/(.+\.kt)\z}, 1]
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
  end
end

def select_lanes(lanes, paths, full_reason: nil, changes: {})
  return [lanes, full_reason] if full_reason
  uncovered = lanes.find do |lane|
    !BASELINE.include?(lane.fetch('case')) &&
      HOST_LANES.values.none? { |cases| cases.include?(lane.fetch('case')) } &&
      DOMAIN_LANES.values.none? { |pattern| lane.fetch('case').match?(pattern) }
  end
  return [lanes, "Unmapped lane #{uncovered.fetch('case')}: full coverage"] if uncovered
  return [lanes, 'Empty or unavailable diff: full coverage'] if paths.nil? || paths.empty?
  selected = []
  consumers = []
  code_changed = false
  paths.each do |path|
    if changes.key?(path)
      cases = changes.fetch(path)
      return [lanes, "Lane infrastructure or unavailable baseline #{path}: full coverage"] unless cases
      selected.concat(lanes.select { |lane| cases.include?(lane['case']) })
      consumers << path
      code_changed = true
      next
    end
    # Both apps inherit this family in Compose/native text. Every MyMada activity
    # (including test hosts) is a consumer; the standalone UI test uses it too.
    return [lanes, 'Shared typography: all MyMada activity, admin and standalone UI consumers'] if domain(path) == 'typography'
    # MyMada retries from Application activity callbacks; admin retries after auth/FCM rotation.
    if domain(path) == 'messaging'
      return [lanes.reject { |lane| lane['module'] == 'ui-android' },
        'Shared registration: MyMada Application and admin auth/messaging consumers']
    end
    next if %w[docs jvm-tests public-assets backend].include?(domain(path))
    code_changed = true
    klass = path[%r{\A(?:apps/mymada|apps/admin|packages/ui-android)/src/androidTest/java/(.+Test)\.kt\z}, 1]&.tr('/', '.')
    source = path[%r{\Aapps/mymada/src/main/java/atlow/chemi/mymada/(.+)\z}, 1]
    source = 'about/AboutScreen.kt' if domain(path) == 'about-artwork'
    helper = path[%r{\Aapps/mymada/src/androidTest/java/atlow/chemi/mymada/(.+)\z}, 1]
    helper ||= 'LocalizedComposeTestActivity.kt' if path == 'apps/mymada/src/debug/java/atlow/chemi/mymada/LocalizedComposeTestActivity.kt'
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
    elsif domain(path) == 'home-backdrop'
      cases = HOST_LANES.fetch('HomePage') + %w[shared-home-ui admin-home integrations-hebrew home-and-integrations navigation-and-compatibility]
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(%w[HomePage lockPage admin shared-ui])
    elsif %w[shared-search licenses shared-labels].include?(domain(path))
      cases = ['admin-home']
      cases += HOST_LANES.fetch('UtillitiesAndTools') unless domain(path) == 'licenses'
      cases += HOST_LANES.fetch('InfoActivityKt') unless domain(path) == 'shared-search'
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(%w[DictionaryAdmin AdminChatsScreen]) unless domain(path) == 'licenses'
      consumers.concat(%w[AboutScreen AdminHome]) unless domain(path) == 'shared-search'
    elsif domain(path) == 'shared-code-picker'
      cases = HOST_LANES.fetch('MokedPage') + ['admin-home']
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(%w[MedicalPickerDialog FakeCallScreen])
    elsif domain(path) == 'send-icon'
      hosts = %w[MokedPage contactChatActivity codeRequest]
      cases = hosts.flat_map { |host| HOST_LANES.fetch(host) } + ['admin-home']
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(hosts + ['FakeCallScreen'])
    elsif domain(path) == 'back-icon'
      # Compose Moked/ToolsWindow plus its native menus; admin owns its own Back callback.
      cases = %w[MokedPage UtillitiesAndTools SettingsPage].flat_map { |host| HOST_LANES.fetch(host) } + ['admin-home']
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(%w[MokedPage UtillitiesAndTools SettingsPage admin])
    elsif domain(path) == 'app-startup'
      # Startup chat preparation and FCM token preservation run in every volunteer process.
      selected.concat(lanes.reject { |lane| %w[admin ui-android].include?(lane['module']) })
    elsif (hosts = SOURCE_HOSTS[source])
      cases = hosts.flat_map { |host| HOST_LANES.fetch(host) }.uniq
      return [lanes, "Missing mapped consumer lane for #{path}: full coverage"] unless
        (cases - lanes.map { |lane| lane.fetch('case') }).empty?
      selected.concat(lanes.select { |lane| cases.include?(lane.fetch('case')) })
      consumers.concat(hosts)
    elsif domain(path) == 'sync'
      # The native runtime now also opens chat from Application, before any screen is entered.
      selected.concat(lanes.reject { |lane| lane['module'] == 'ui-android' })
    elsif (pattern = DOMAIN_LANES[domain(path)])
      selected.concat(lanes.select { |lane| lane.fetch('case').match?(pattern) })
    else
      return [lanes, "Shared or unrecognized path #{path}: full coverage"]
    end
  end
  return [[], 'No app runtime changes: emulator lanes omitted; see android_required for build/JVM/lint selection'] unless code_changed
  selected.concat(lanes.select { |lane| lane['api'] == 37 && BASELINE.include?(lane.fetch('case')) })
  reason = 'Affected groups plus primary API37 smoke; legacy only for explicit consumers'
  reason += "; verified consumers: #{consumers.uniq.join(', ')}" unless consumers.empty?
  [lanes.select { |lane| selected.include?(lane) }, reason]
end

def android_required?(paths, full_reason: nil)
  return true if full_reason || paths.nil? || paths.empty?
  !(paths.any? { |path| domain(path) == 'backend' } &&
    paths.all? { |path| %w[backend docs].include?(domain(path)) })
end

def event_diff(event_name, event, directory = '.', verified_base: method(:verified_component_base))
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
    base = verified_base.call(head, directory)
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

def self_test(lanes)
  require_relative 'git-fixture'
  check = ->(condition, label) { raise label unless condition }
  main = 'apps/mymada/src/main/java/atlow/chemi/mymada/'
  android_test = 'apps/mymada/src/androidTest/java/atlow/chemi/mymada/'
  score_paths = %w[tools/ScoreControls.kt tools/apgar/ApgarScreen.kt tools/glasgow/GlasgowScreen.kt]
  scores, = select_lanes(lanes, score_paths.map { |path| main + path } +
    %w[tools/apgar/ApgarScreenTest.kt tools/glasgow/GlasgowScreenTest.kt].map { |path| android_test + path })
  expected_scores = lanes.select { |lane| %w[tools-ui pulse-audio-compatibility navigation-and-compatibility].include?(lane['case']) || (lane['api'] == 37 && lane['case'] == 'platform-alone') }
  check.call(scores == expected_scores, 'Score slice must retain both APIs, calculator and navigation coverage')
  score_paths.each do |path|
    check.call(select_lanes(lanes, [main + path]).first == expected_scores, "Missing score consumer mapping: #{path}")
  end
  %w[tools.apgar.ApgarScreenTest tools.glasgow.GlasgowScreenTest tools.pulse.PulseScreenTest ToolsBackNavigationTest].each do |test|
    owners = test_lanes(lanes, "atlow.chemi.mymada.#{test}")
    check.call(!owners.empty? && (owners - scores).empty?, "Score consumer lost: #{test}")
  end
  check.call(select_lanes(lanes, [main + 'tools/UnknownControls.kt']).first == lanes, 'Unknown shared controls must retain full fallback')
  activity_hosts = %w[contactChatActivity codeRequest codeC lockPage]
  check.call(SOURCE_HOSTS.fetch('ui/ActivityContent.kt') == activity_hosts &&
    select_lanes(lanes, [main + 'ui/ActivityContent.kt']).first ==
      lanes.select { |lane| (lane['api'] == 37 && BASELINE.include?(lane['case'])) ||
        activity_hosts.any? { |host| HOST_LANES.fetch(host).include?(lane['case']) } },
    'Shared activity background must cover chat, activation, request and volunteer screens')
  dispatch = select_lanes(lanes, [main + 'integrations/DispatchConfirmation.kt']).first
  simulator = select_lanes(lanes, ['apps/admin/src/main/java/atlow/mymadaadmin/FakeCallScreen.kt']).first
  send_screens = %w[CustomDispatchScreen TeamScreen FormScreen ActivationRequestScreen ChatScreen].flat_map do |screen|
    select_lanes(lanes, [main + "integrations/#{screen}.kt"]).first
  end
  %w[packages/ui-android apps/mymada].each do |root|
    chosen = select_lanes(lanes, ["#{root}/src/main/res/drawable/ic_send.xml"]).first
    check.call(chosen == lanes.select { |lane| (send_screens + simulator).include?(lane) }, "Send icon coverage: #{root}")
  end
  { 'FakeCallScreen' => 'AdminHomeTest', 'AdminDictionaryScreen' => 'AdminHomeTest',
    'AdminVitals' => 'AdminHomeTest', 'AdminChatsScreen' => 'AdminChatsTest',
    'AdminUsersScreen' => 'AdminUsersTest', 'ActivationRequestsScreen' => 'ActivationRequestsTest' }.each do |screen, test|
    ["apps/admin/src/main/java/atlow/mymadaadmin/#{screen}.kt",
     'packages/ui-android/src/main/java/dev/mymada/ui/AppControls.kt'].each do |file|
      chosen = select_lanes(lanes, [file]).first
      check.call(chosen.any? { |lane| assigned?(lane, "atlow.mymadaadmin.#{test}") }, "#{file} lost #{test} coverage")
    end
  end
  %w[CodePicker.kt MedicalCatalog.kt].each do |file|
    chosen = select_lanes(lanes, ["packages/ui-android/src/main/java/dev/mymada/ui/#{file}"]).first
    check.call(chosen == lanes.select { |lane| (dispatch + simulator).include?(lane) }, "Shared picker consumers missing for #{file}")
  end
  %w[DispatchIntegrationTest TeamIntegrationTest MedicalPickerTest].each do |test|
    owners = test_lanes(lanes, "atlow.chemi.mymada.integrations.#{test}")
    check.call(!owners.empty? && (owners - dispatch).empty?, "Dispatch confirmation lost #{test}")
  end
  %w[integrations/ChatScreen.kt].each do |path|
    chosen, why = select_lanes(lanes, [main + path])
    check.call(chosen == select_lanes(lanes, [main + 'contactChatActivity.kt']).first &&
      why.include?('verified consumers: contactChatActivity'),
      "Chat rendering/model must retain every activity consumer: #{path}")
    owners = test_lanes(lanes, 'atlow.chemi.mymada.integrations.FirebaseClientLocalAcceptanceTest')
    check.call(!owners.empty? && (owners - chosen).empty?, "Chat fixture consumer lost: #{path}")
  end
  check.call(select_lanes(lanes, [main + 'integrations/ChatScreen.kt', 'apps/mymada/src/main/res/drawable/unknown.xml']).first == lanes,
    'Known chat consumers must not hide unknown resource changes')
  shared_home = 'packages/ui-android/src/main/java/dev/mymada/ui/HomeLayout.kt'
  backdrop = 'packages/ui-android/src/main/java/dev/mymada/ui/HomeBackdrop.kt'
  %w[packages/ui-android/src/main/java/dev/mymada/ui/HomeBackdrop.kt apps/mymada/src/main/res/drawable/curve_toolbar_bg.xml].each do |path|
    chosen = select_lanes(lanes, [path]).first
    cases = HOST_LANES.fetch('HomePage') + %w[shared-home-ui admin-home integrations-hebrew home-and-integrations navigation-and-compatibility]
    check.call(chosen == lanes.select { |lane| cases.include?(lane['case']) },
      "Shared backdrop lost an actual home/volunteer/admin consumer: #{path}")
  end
  %w[home/HomeContent.kt integrations/VolunteerScreen.kt].each do |source|
    chosen = select_lanes(lanes, [main + source]).first
    check.call((chosen - select_lanes(lanes, [backdrop]).first).empty?,
      "Backdrop does not cover changed consumer #{source}")
  end
  check.call(select_lanes(lanes, [backdrop, 'packages/ui-android/src/main/res/drawable/unknown.xml']).first == lanes,
    'Backdrop mapping must retain unknown-resource fallback')
  messaging = 'packages/common-android/src/main/java/dev/mymada/common/DeviceRegistration.kt'
  check.call(select_lanes(lanes, [messaging]).first == lanes.reject { |lane| lane['module'] == 'ui-android' },
    'Shared messaging must cover both app consumers, including Application hosts')
  check.call(select_lanes(lanes, ['packages/common-android/src/main/java/dev/mymada/common/Unknown.kt']).first == lanes,
    'Unknown common business-logic paths retain full fallback')
  check.call(select_lanes(lanes, ['packages/common-android/build.gradle']).first == lanes,
    'Common module configuration retains full fallback')
  shared_chat = select_lanes(lanes, ['packages/ui-android/src/main/java/dev/mymada/ui/ChatMessage.kt']).first
  search_consumers = select_lanes(lanes, [main + 'UtillitiesAndTools.kt',
    'apps/admin/src/main/java/atlow/mymadaadmin/AdminChatsScreen.kt']).first
  %w[java/dev/mymada/ui/SearchTopBar.kt res/drawable/ic_search_close.xml res/drawable/ic_add.xml res/drawable/ic_search.xml].each do |file|
    check.call(select_lanes(lanes, ["packages/ui-android/src/main/#{file}"]).first == search_consumers,
      "Shared search must cover dictionary and admin chat: #{file}")
  end
  license_consumers = select_lanes(lanes, [main + 'about/AboutScreen.kt',
    'apps/admin/src/main/java/atlow/mymadaadmin/MainActivity.kt']).first
  %w[drawable-nodpi/privacy_mask.png drawable/ic_licenses.xml].each do |icon|
    check.call(select_lanes(lanes, ["apps/mymada/src/main/res/#{icon}"]).first ==
      select_lanes(lanes, [main + 'about/AboutScreen.kt']).first, "About artwork: #{icon}")
  end
  ['java/dev/mymada/ui/LicenseButton.kt', 'assets/licenses/Open Sans Hebrew.txt'].each do |file|
    check.call(select_lanes(lanes, ["packages/ui-android/src/main/#{file}"]).first == license_consumers,
      "Licenses must cover About and admin home: #{file}")
  end
  %w[values values-en].each do |locale|
    labels = select_lanes(lanes, ["packages/ui-android/src/main/res/#{locale}/strings.xml"]).first
    check.call(labels == lanes & (license_consumers + search_consumers), "Shared labels must cover both features: #{locale}")
  end
  check.call(select_lanes(lanes, ['apps/mymada/src/main/res/menu/search_menu.xml']).first ==
    select_lanes(lanes, [main + 'fragments/DictionaryAdmin.kt']).first, 'Search menu must cover dictionary')
  %w[apps/admin/src/main/java/atlow/mymadaadmin/AdminConversationScreen.kt apps/mymada/src/main/java/atlow/chemi/mymada/integrations/ChatScreen.kt].each do |path|
    check.call((select_lanes(lanes, [path]).first - shared_chat).empty?, "Shared message must cover #{path}")
  end
  %w[ActivationRequests.kt ActivationRequestsScreen.kt AdminRequestsBackend.kt AdminRevisionObserver.kt AdminObservationEffect.kt AdminChats.kt AdminChatsScreen.kt AdminConversation.kt AdminConversationScreen.kt AdminUsers.kt AdminUsersScreen.kt AdminInvitations.kt AdminInvitationsScreen.kt AdminApi.kt LoginScreen.kt MainActivity.kt AdminSession.kt AdminFirebase.kt].each do |file|
    chosen = select_lanes(lanes, ["apps/admin/src/main/java/atlow/mymadaadmin/#{file}"]).first
    check.call(chosen == lanes.select { |lane| lane['case'] == 'admin-home' ||
      (lane['api'] == 37 && BASELINE.include?(lane['case'])) }, "Admin request consumer missing: #{file}")
    %w[atlow.mymadaadmin.ActivationRequestsTest atlow.mymadaadmin.AdminUsersTest atlow.mymadaadmin.AdminSessionTest atlow.mymadaadmin.AdminInvitationsTest atlow.mymadaadmin.AdminApiTest atlow.mymadaadmin.AdminChatsTest].each do |consumer|
      check.call(chosen.any? { |lane| assigned?(lane, consumer) },
        "Session-owned navigation consumer missing for #{file}: #{consumer}")
    end
  end
  %w[apps/admin/src/main/AndroidManifest.xml apps/admin/build.gradle
     apps/admin/src/main/res/values/strings.xml apps/admin/src/main/res/values-en/strings.xml].each do |path|
    chosen = select_lanes(lanes, [path]).first
    check.call(chosen.any? { |lane| assigned?(lane, 'atlow.mymadaadmin.AdminInvitationsTest') },
      "Invitation link/locale consumer missing: #{path}")
  end
  %w[AndroidManifest.xml res/xml/locales_config.xml res/drawable/ic_arrow_back.xml res/drawable/ic_invitation_add.xml].each do |file|
    chosen = select_lanes(lanes, ["apps/admin/src/main/#{file}"]).first
    check.call(chosen == lanes.select { |lane| lane['case'] == 'admin-home' ||
      (lane['api'] == 37 && BASELINE.include?(lane['case'])) }, "Admin locale/navigation consumer missing: #{file}")
  end
  %w[AdminUsersScreen.kt AdminInvitationsScreen.kt].each do |file|
    chosen = select_lanes(lanes, ["apps/admin/src/main/java/atlow/mymadaadmin/#{file}"]).first
    check.call(chosen.any? { |lane| assigned?(lane, 'atlow.mymadaadmin.AdminUsersTest') },
      "Shared user-category badge account-card consumer missing: #{file}")
    check.call(chosen.any? { |lane| assigned?(lane, 'atlow.mymadaadmin.AdminInvitationsTest') },
      "Shared user-category badge invitation-card/detail and form regression missing: #{file}")
  end
  %w[packages/ui-android/src/main/res/drawable/ic_back.xml apps/mymada/src/main/res/drawable/ic_back.xml].each do |file|
    chosen = select_lanes(lanes, [file]).first
    cases = %w[MokedPage UtillitiesAndTools SettingsPage].flat_map { |host| HOST_LANES.fetch(host) } + ['admin-home']
    check.call(chosen == lanes.select { |lane| cases.include?(lane['case']) ||
      (lane['api'] == 37 && BASELINE.include?(lane['case'])) }, "Shared Back icon consumer missing: #{file}")
  end
  %w[SyncReplica.kt SyncWakeScheduler.kt SyncRefresh.kt SyncularClient.kt].each do |source|
    chosen = select_lanes(lanes, ["packages/syncular-android/src/main/java/dev/mymada/syncular/#{source}"]).first
    check.call(chosen.any? { |lane| lane['case'] == 'admin-home' },
      'Native sync runtime must cover its admin consumer')
    check.call(chosen.any? { |lane| assigned?(lane, 'atlow.chemi.mymada.integrations.ChatIntegrationTest') },
      'Native sync runtime must cover its MyMada chat consumer')
    test_lanes(lanes, 'atlow.chemi.mymada.dictionary.DictionarySyncTest').each do |lane|
      check.call(chosen.include?(lane), 'Native sync runtime must cover dictionary local reads during sync')
    end
  end
  %w[settings/SettingsContent.kt fragments/SettingsAdvanced.kt].each do |path|
    chosen, why = select_lanes(lanes, [main + path])
    check.call(chosen.map { |lane| lane['case'] }.uniq.sort == HOST_LANES.fetch('SettingsPage').sort &&
      why.include?('verified consumers: SettingsPage'),
      "Native font consumer must retain all Settings host lanes: #{path}")
  end
  %w[packages/ui-android/src/main/java/dev/mymada/ui/AppTypography.kt
     packages/ui-android/src/main/res/font/opensans_hebrew.ttf
     apps/mymada/src/main/res/font/opensans_hebrew.ttf
     apps/mymada/src/main/java/atlow/chemi/mymada/ui/AppTypography.kt].each do |path|
    chosen, why = select_lanes(lanes, [path])
    check.call(chosen == lanes && why.start_with?('Shared typography:'),
      "Shared font must explicitly cover both apps, native hosts and standalone UI: #{path}")
  end
  check.call(select_lanes(lanes, ['packages/ui-android/src/main/java/dev/mymada/ui/UnknownTheme.kt']).first == lanes,
    'Unknown shared UI must retain full fallback')
  home_ui, = select_lanes(lanes, [shared_home])
  check.call((select_lanes(lanes, ['apps/admin/src/main/java/atlow/mymadaadmin/MainActivity.kt']).first - home_ui).empty?,
    'Shared home tiles must cover the Admin paired grid')
  check.call(home_ui.map { |lane| [lane['api'], lane['case']] }.sort ==
    [[37, 'admin-home'], [37, 'home-and-integrations'], [37, 'platform-alone'], [37, 'settings-and-history'], [37, 'shared-home-ui']],
    'Shared Home UI must select only its consumer batches and primary smoke')
  check.call(android_required?([shared_home]), 'Shared UI must build and lint the consuming app')
  %w[apps/admin/build.gradle apps/admin/src/main/AndroidManifest.xml
     apps/admin/src/main/java/atlow/mymadaadmin/MainActivity.kt
     apps/admin/src/main/java/atlow/mymadaadmin/AdminSession.kt
     apps/admin/src/main/java/atlow/mymadaadmin/AdminFirebase.kt
     apps/admin/src/androidTest/java/atlow/mymadaadmin/AdminSessionTest.kt
     apps/admin/src/main/res/values/strings.xml
     apps/admin/src/androidTest/java/atlow/mymadaadmin/AdminHomeTest.kt].each do |path|
    chosen, = select_lanes(lanes, [path])
    check.call(chosen.map { |lane| lane['case'] }.sort == %w[admin-home platform-alone] &&
      chosen.find { |lane| lane['case'] == 'admin-home' }['module'] == 'admin',
      "Admin consumer must run its own APK and baseline: #{path}")
  end
  check.call(lanes.select { |lane| lane['module'] == 'admin' }.all? { |lane| lane['api'] >= 26 },
    'Admin-only minSdk26 must not be assigned to legacy API24 devices')
  library_test = 'packages/ui-android/src/androidTest/java/dev/mymada/ui/HomeLayoutTest.kt'
  library_lanes, = select_lanes(lanes, [library_test])
  check.call(library_lanes.map { |lane| lane['case'] }.sort == %w[platform-alone shared-home-ui] &&
    library_lanes.find { |lane| lane['case'] == 'shared-home-ui' }['module'] == 'ui-android',
    'Library tests must run their own instrumentation module, not the app test APK')
  check.call(select_lanes(lanes, [shared_home, 'services/backend/src/index.ts']).first == home_ui &&
    android_required?([shared_home, 'services/backend/src/index.ts']),
    'Backend changes must not hide shared UI consumers')
  check.call(select_lanes(lanes, [shared_home, main + 'tools/ScoreControls.kt']).first ==
    lanes.select { |lane| (home_ui + scores).include?(lane) }, 'Mixed UI changes must union consumer lanes')
  %w[packages/ui-android/build.gradle packages/ui-android/src/main/java/dev/mymada/ui/Unknown.kt
     packages/ui-android/src/main/res/values/colors.xml].each do |path|
    check.call(select_lanes(lanes, [path]).first == lanes, "Unmapped/shared build changes need full coverage: #{path}")
  end
  %w[home.HomeCardsTest home.HomeScreenTest home.AdsLocalAcceptanceTest home.HomeMemoryTest
     about.AboutScreenTest about.AboutMemoryTest settings.ContractionNavigationTest].each do |consumer|
    owners = test_lanes(lanes, "atlow.chemi.mymada.#{consumer}")
    check.call(!owners.empty? && (owners - home_ui).empty?, "Shared Home UI consumer lost: #{consumer}")
  end
  %w[legacy-settings integrations-legacy-input integrations-platform navigation-and-compatibility].each do |name|
    lane = lanes.find { |job| job['api'] == 24 && job['case'] == name }
    check.call(lane && !lane.key?('packages'), "#{name} must use reviewed legacy contracts, not whole packages")
  end
  check.call(lanes.none? { |lane| lane['api'] == 24 && %w[home-and-integrations document-policy-fixtures metronome-call-visuals listener-native listener-rn].include?(lane['case']) },
    'Legacy matrix must not resurrect primary-only functional/state duplicates')
  navigation = lanes.find { |job| job['api'] == 24 && job['case'] == 'navigation-and-compatibility' }
  check.call(!assigned?(navigation, 'atlow.chemi.mymada.ToolsBackNavigationTest#systemEdgeGestureClosesDrawerBeforeLeaving'),
    'API24 must not claim the API29+ edge-gesture early return as coverage')
  %w[settings.ContractionHistoryTest settings.ContractionStoreTest settings.ContractionNavigationTest settings.ContractionRecoveryTest].each do |test|
    primary = test_lanes(lanes, "atlow.chemi.mymada.#{test}").select { |job| job['api'] == 37 }
    check.call(primary.length == 1 && primary.first['case'] == 'settings-and-history',
      "History/recovery must have one primary batch: #{test}")
  end
  %w[tools/vitals/VitalsScreen.kt dictionary/DictionaryModel.kt].each do |path|
    check.call(select_lanes(lanes, [main + path]).first.any? { |job| job['case'] == 'home-and-integrations' },
      "Medical integration consumer lost after batch split: #{path}")
  end
  check.call(select_lanes(lanes, [main + 'tools/ScoreControls.kt', '.github/scripts/select-android-lanes.rb']).first == lanes,
    'Selector engine edits must retain global coverage')
  # Real diffs from #221/#222/#224/#225, independent of those branches existing.
  slices = {
    221 => %w[InfoActivityKt.kt home/HomeContent.kt privacy/PrivacyActivity.kt settings/DetectionStateEffect.kt],
    222 => %w[MokedPage.kt settings/DetectionStateEffect.kt tools/ToolsWindow.kt],
    224 => %w[codeRequest.kt contactChatActivity.kt],
    225 => %w[MokedPage.kt home/HomeContent.kt tools/ToolsWindow.kt ui/ScreenToolbar.kt]
  }
  selections = slices.to_h do |number, files|
    paths = files.map { |file| main + file } + ['AGENTS.md']
    if number == 224
      paths += %w[ActivationIntegrationTest ChatIntegrationTest NativeDetectionAssertions].map do |name|
        android_test + "integrations/#{name}.kt"
      end
    end
    chosen, = select_lanes(lanes, paths)
    check.call(chosen.size < lanes.size, "##{number} must not select unrelated lanes")
    check.call(chosen.any? { |lane| lane['case'] == 'platform-alone' && lane['api'] == 37 },
      "##{number} lost primary compatibility baseline")
    [number, chosen]
  end
  check.call(selections[224].map { |lane| lane['case'] }.uniq.sort ==
    %w[chat-theme-alone home-and-integrations integrations-hebrew integrations-legacy-input integrations-platform navigation-and-compatibility platform-alone].sort,
    'Native menus must cover EN/HE, navigation, theme and compatibility without unrelated emulators')
  %w[monitor-lifecycle listener-settings-route detection-permission-cancel notification-grant
    notification-deny notification-dismiss notification-settings settings-and-history
    metronome-call-visuals document-policy-fixtures tools-ui].each do |name|
    [221, 222, 225].each do |number|
      check.call(selections[number].include?(lanes.find { |lane| lane['case'] == name }),
        "##{number} lost lifecycle/permission/host coverage: #{name}")
    end
  end
  helper = android_test + 'integrations/NativeDetectionAssertions.kt'
  helper_lanes, helper_reason = select_lanes(lanes, [helper])
  submission_lanes, submission_reason = select_lanes(lanes, [android_test + 'integrations/SubmissionAnalyticsFixture.kt'])
  check.call(submission_lanes == helper_lanes && submission_reason.include?('AccessRequestFlowTest'),
    'Submission analytics must cover chat, activation and access request fixtures')
  check.call(helper_lanes.map { |lane| lane['case'] }.uniq.sort ==
    %w[home-and-integrations integrations-legacy-input integrations-platform integrations-hebrew platform-alone].sort, 'Shared helper lost either localized consumer')
  check.call(helper_reason.include?('ChatIntegrationTest') && helper_reason.include?('ActivationIntegrationTest'),
    'Shared helper causes must name both consumers')
  mixed_shared, = select_lanes(lanes, [helper, main + 'privacy/PrivacyActivity.kt'])
  check.call((helper_lanes - mixed_shared).empty? &&
    mixed_shared.count { |lane| lane['case'] == 'document-policy-fixtures' } == 1, 'Mixed shared changes must union coverage')
  check.call(select_lanes(lanes, [helper, 'apps/mymada/src/main/res/values/styles.xml']).first == lanes,
    'Known helper must not hide a global change')
  check.call(select_lanes(lanes, [android_test + 'integrations/UnknownAssertions.kt']).first == lanes,
    'Unknown helpers must retain full fallback')
  {
    'TestCapture.kt' => /\bTestCapture\b/,
    'calls/CallFixture.kt' => /\bconfigureCallFixture\b/,
    'TestShell.kt' => /\b(TestShell|configureCallFixture)\b/
  }.each do |file, references|
    callers = Dir.glob("#{android_test}**/*Test.kt").select { |path| File.read(path).match?(references) }
    consumers = callers.map { |path| path.delete_prefix(android_test).delete_suffix('.kt').tr('/', '.') }
    check.call(HELPER_TESTS.fetch(file).sort == consumers.sort, "Incorrect helper consumers: #{file}")
    selected, = select_lanes(lanes, [android_test + file])
    check.call(selected != lanes && selected == select_lanes(lanes, callers).first,
      "Helper-only changes must run all consumer lanes: #{file}")
  end
  host_path = 'apps/mymada/src/debug/java/atlow/chemi/mymada/LocalizedComposeTestActivity.kt'
  host_lanes, = select_lanes(lanes, [host_path])
  check.call(host_lanes.map { |lane| lane['case'] }.uniq.sort ==
    %w[integrations-legacy-input home-and-integrations chat-theme-alone platform-alone settings-and-history].sort,
    'Localized Compose host must select all verified consumers')
  Dir.glob("#{android_test}**/*Test.kt").each do |file|
    next unless File.read(file).include?('LocalizedComposeTestActivity')
    consumer = file.delete_prefix(android_test).delete_suffix('.kt').tr('/', '.')
    check.call(HELPER_TESTS.fetch('LocalizedComposeTestActivity.kt').include?(consumer),
      "Unmapped localized Compose host consumer: #{consumer}")
  end
  without_integrations = lanes.reject { |lane| lane['case'].start_with?('integrations-') || lane['case'] == 'home-and-integrations' }
  check.call(select_lanes(without_integrations, [helper]).first == without_integrations,
    'Missing helper owners must retain full fallback')

  # Keep the verified mapping honest as callers and instrumentation evolve.
  check.call(Dir.glob("#{main}**/*.kt").select { |file| File.read(file).match?(/^\s*activityContent\b/) }
    .map { |file| File.basename(file, '.kt') }.sort == activity_hosts.sort, 'Unmapped activityContent caller')
  check_feature_data(lanes, main, android_test)
  oxygen, = select_lanes(lanes, [main + 'oxygen/OxygenCalculation.kt'])
  feature_path = '.github/android-lanes/alerts.yml'
  feature = FEATURES.fetch(feature_path)
  overlay = feature.fetch('include').find { |lane| lane['case'] == 'overlay-allowed' }
  amended = lambda do |fields|
    updated = feature.merge('include' => feature['include'].map { |lane| lane == overlay ? lane.merge(fields) : lane })
    {feature_path => changed_cases(feature, updated, HOST_LANES, lanes)}
  end
  assignment = amended.call('tests' => overlay.fetch('tests') + ',fixture.ExampleTest')
  affected = select_lanes(lanes, [feature_path, main + 'oxygen/OxygenScreen.kt'], changes: assignment).first
  check.call(affected == lanes.select { |lane| lane['case'] == 'overlay-allowed' || oxygen.include?(lane) },
    'Adding an overlay test must retain both APIs, smoke and other changed consumers')
  before = {'helpers' => {'Fixture.kt' => ['calls.OverlayLifecycleTest']}}
  after = {'helpers' => {'Fixture.kt' => ['calls.CallRecoveryTest']}}
  check.call(changed_cases(before, after, HOST_LANES, lanes).sort == %w[call-recovery overlay-allowed overlay-denied],
    'Reassigned helpers must retain both old and new test owners')
  begin
    read_feature("sources: {}\nsources: {}\n", feature_path)
    raise 'Duplicate feature keys silently replaced coverage'
  rescue RuntimeError => error
    raise unless error.message.include?('Duplicate YAML key')
  end
  infrastructure = amended.call('overlay' => 'deny')
  check.call(select_lanes(lanes, [feature_path], changes: infrastructure).first == lanes &&
    select_lanes(lanes, [feature_path]).first == lanes &&
    select_lanes(lanes, [feature_path, '.github/scripts/android-lane-data.rb'], changes: assignment).first == lanes,
    'Device settings, unavailable baseline or engine changes must retain full coverage')
  %w[calls/Unknown.kt integrations/Unknown.kt recieversAndServices/Unknown.kt].each do |source|
    check.call(select_lanes(lanes, [main + source]).first == lanes, "Unreviewed source narrowed: #{source}")
  end
  {
    'ScoreChoice' => ['tools/ScoreControls.kt', %w[tools/apgar/ApgarScreen.kt tools/glasgow/GlasgowScreen.kt]],
    'ScoreInfoCard' => ['tools/ScoreControls.kt', %w[tools/apgar/ApgarScreen.kt tools/glasgow/GlasgowScreen.kt]],
    'HomeLayout' => [nil, %w[home/HomeContent.kt]],
    'HomeTile' => [nil, %w[home/HomeContent.kt]]
  }.each do |symbol, (definition, callers)|
    Dir.glob("#{main}**/*.kt").each do |file|
      relative = file.delete_prefix(main)
      next if relative == definition || !File.read(file).match?(/\b#{symbol}\s*\(/)
      check.call(callers.include?(relative), "Unmapped #{symbol} caller: #{relative}")
    end
  end
  Dir.glob('apps/*/src/{main,androidTest}/**/*.kt').each do |file|
    next unless File.read(file).match?(/\bdev\.mymada\.ui\.(?:HomeLayout|HomeTile)\b/)
    check.call([main + 'home/HomeContent.kt', 'apps/admin/src/main/java/atlow/mymadaadmin/MainActivity.kt'].include?(file),
      "New shared Home UI consumer needs a lane mapping: #{file}")
  end
  menu_lanes, = select_lanes(lanes, [main + 'settings/DetectionMenuActivity.kt'])
  controls, = select_lanes(lanes, [main + 'settings/DetectionControls.kt'])
  direct, = select_lanes(lanes, [main + 'MokedPage.kt', main + 'SettingsPage.kt', main + 'UtillitiesAndTools.kt'])
  check.call(controls.size < lanes.size && ((menu_lanes + direct) - controls).empty?,
    'Detection controls must cover shared menu and direct toggle hosts')
  %w[HomePage InfoActivityKt PrivacyActivity contactChatActivity codeRequest].each do |host|
    HOST_LANES.fetch(host).each do |name|
      check.call(menu_lanes.select { |lane| lane['case'] == name } == lanes.select { |lane| lane['case'] == name },
        "Shared detection menu lost #{host} lane #{name}")
    end
  end
  Dir.glob("#{android_test}**/*Test.kt").each do |file|
    next unless File.read(file).include?('assertNativeDetectionUpdates(')
    consumer = file.delete_prefix(android_test).delete_suffix('.kt').tr('/', '.')
    check.call(HELPER_TESTS.fetch('integrations/NativeDetectionAssertions.kt').include?(consumer),
      "Unmapped native-menu helper consumer: #{consumer}")
  end
  tool_metrics, = select_lanes(lanes, [main + 'tools/ToolAnalytics.kt'])
  tool_fixture, = select_lanes(lanes, [android_test + 'ToolAnalyticsFixture.kt'])
  check.call(tool_metrics.size < lanes.size && (tool_fixture - tool_metrics).empty?,
    'Tool metrics must cover all fixture consumers')
  %w[tools/ToolsWindow.kt tools/ToolCatalog.kt settings/ToolSettingsScreen.kt fragments/BlsProtocoles.kt
    documents/DocumentsScreen.kt].each do |path|
    hosts = case path
            when 'settings/ToolSettingsScreen.kt' then %w[SettingsPage]
            when 'tools/ToolsWindow.kt', 'tools/ToolCatalog.kt' then %w[UtillitiesAndTools SettingsPage]
            else %w[UtillitiesAndTools]
            end
    expected = select_lanes(lanes, hosts.map { |host| main + "#{host}.kt" }).first
    check.call(select_lanes(lanes, [main + path]).first == expected, "Tool or document consumer missing: #{path}")
  end
  metro, = select_lanes(lanes, [android_test + 'MetroAnalyticsFixture.kt'])
  %w[apps/mymada/src/main/assets/document-links.json scripts/document-links.swift scripts/document-contents.json].each do |path|
    check.call(select_lanes(lanes, [path]).first == select_lanes(lanes, [main + 'documents/DocumentStore.kt']).first,
      "PDF link data must run document fixtures: #{path}")
  end
  check.call(select_lanes(lanes, [main + 'ui/AppDialog.kt']).first.any? { |lane| lane['case'] == 'document-policy-fixtures' },
    'Shared dialogs must cover the document page picker')
  %w[MetronomeControlTest MetronomePermissionTest RemainingBridgeTest].each do |test|
    owners = test_lanes(lanes, "atlow.chemi.mymada.#{test}")
    check.call(!owners.empty? && (owners - metro).empty? && metro.size < lanes.size,
      "Metronome analytics fixture must cover #{test}")
  end
  check.call(oxygen.size < lanes.size, 'Feature changes must reduce lanes')
  check.call(oxygen.any? { |lane| lane['case'] == 'oxygen-hebrew' }, 'Hebrew variant lost')
  BASELINE.each { |name| check.call(oxygen.any? { |lane| lane['case'] == name }, "Baseline lost: #{name}") }
  check.call(oxygen.select { |lane| lane['case'] == 'platform-alone' }.map { |lane| lane['api'] } == [37], 'Pure functional edits need only primary smoke')
  %w[navigation-and-compatibility settings-and-history startup-upgrade widget-reinstall].each do |name|
    check.call(oxygen.none? { |lane| lane['case'] == name }, "Unrelated expensive lane selected: #{name}")
  end
  check.call(oxygen.all? { |lane| lane['api'] == 37 }, 'Oxygen must not boot a legacy device without a version-dependent contract')
  calls, = select_lanes(lanes, [main + 'recieversAndServices/GrobootRec.kt'])
  %w[PermissionGuide NotificationPermission].each do |source|
    permission, = select_lanes(lanes, [main + "permissions/#{source}.kt"])
    check.call(permission.select { |lane| lane['case'] == 'monitor-lifecycle' }.map { |lane| lane['api'] }.sort == [24, 37],
      "#{source} must cover legacy and current settings intents")
    %w[notification-settings metronome-permission-grant metronome-permission-deny].each do |name|
      check.call(permission.any? { |lane| lane['case'] == name }, "#{source} lost #{name}")
    end
  end
  %w[notification-grant notification-deny notification-dismiss notification-settings listener-native listener-rn listener-both overlay-allowed overlay-denied external-audio].each do |name|
    check.call(calls.any? { |lane| lane['case'] == name }, "Call variant lost: #{name}")
  end
  %w[smsRes.kt calls/CallAlertAnalytics.kt].each do |path|
    check.call(select_lanes(lanes, [main + path]).first == calls, "Alert outcome consumer lost: #{path}")
  end
  alert_fixture, = select_lanes(lanes, [android_test + 'calls/CallAlertAnalyticsFixture.kt'])
  %w[calls.CallRouteTest calls.OverlayLifecycleTest calls.CallAlertPlaybackTest calls.CallPopupComposeTest UpgradeEntryPointTest].each do |test|
    owners = test_lanes(lanes, "atlow.chemi.mymada.#{test}")
    check.call(!owners.empty? && (owners - calls).empty?, "Popup consumer lost: #{test}")
    check.call((owners - alert_fixture).empty?, "Alert fixture must cover #{test}") if test.match?(/CallRoute|Overlay/)
  end
  vitals, = select_lanes(lanes, [main + 'tools/vitals/VitalsScreen.kt'])
  admin_vitals = select_lanes(lanes, ['apps/admin/src/main/java/atlow/mymadaadmin/AdminVitals.kt']).first
  check.call(admin_vitals == select_lanes(lanes, ['apps/admin/src/main/java/atlow/mymadaadmin/MainActivity.kt']).first &&
    select_lanes(lanes, ['packages/common-android/src/main/java/dev/mymada/common/VitalRange.kt']).first ==
      lanes.select { |lane| vitals.include?(lane) || admin_vitals.include?(lane) },
    'Shared vital ranges must cover both calculator and admin editor')
  %w[tools/vitals/Vitals.kt tools/vitals/VitalsStore.kt fragments/VitalsChecker.kt].each do |path|
    check.call(select_lanes(lanes, [main + path]).first == vitals, "Vitals cache consumer lost: #{path}")
  end
  %w[vitals-alone legacy-ui].each do |name|
    check.call(vitals.any? { |lane| lane['case'] == name }, "Image variant lost: #{name}")
  end
  check.call(vitals.any? { |lane| lane['case'] == 'home-and-integrations' }, 'Medical integration consumer lost')
  docs, = select_lanes(lanes, ['AGENTS.md', 'README.md'])
  check.call(docs.empty?, 'Docs-only must omit emulators')
  assets = ['public-assets/als[1].pdf', 'public-assets/privacy.html', 'protected-assets/dispatch-v1.json',
    '.github/workflows/assets.yml', '.github/workflows/public-assets.yml']
  check.call(select_lanes(lanes, assets).first.empty?, 'Assets and publishing workflow must omit emulators')
  check.call(select_lanes(lanes, assets + [main + 'oxygen/OxygenScreen.kt']).first == oxygen,
    'Assets and publishing workflow must not hide app changes')
  bridge = %w[packages/syncular-android/bridge.c packages/syncular-android/build.gradle
    packages/syncular-android/src/main/java/dev/mymada/syncular/SyncularClient.kt
    .github/workflows/syncular-android.yml]
  sync_lanes = select_lanes(lanes, bridge).first
  %w[DictionarySync.kt SyncDictionarySource.kt DictionaryModel.kt DictionaryEntry.kt DictionaryScreen.kt].each do |file|
    chosen, = select_lanes(lanes, [main + "dictionary/#{file}"])
    %w[DictionarySyncTest DictionaryContractTest DictionaryScreenTest].each do |test|
      test_lanes(lanes, "atlow.chemi.mymada.dictionary.#{test}").each do |lane|
        check.call(chosen.include?(lane), "#{file} must retain dictionary native, contract and UI consumers")
      end
    end
    test_lanes(lanes, 'atlow.chemi.mymada.integrations.MedicalLocalAcceptanceTest').each do |lane|
      check.call(chosen.include?(lane), "#{file} must retain local dictionary acceptance")
    end
    check.call((chosen - sync_lanes).empty?, 'Shared native runtime must cover dictionary consumers')
  end
  check.call(test_lanes(lanes, 'atlow.chemi.mymada.dictionary.DictionarySyncTest').map { |lane| lane['api'] }.sort == [24, 37],
    'Dictionary native contracts require API24 and API37 lanes')
  dictionary_schema_lanes, = select_lanes(lanes, ['apps/mymada/src/main/assets/dictionary-sync-schema.json'])
  check.call(dictionary_schema_lanes == select_lanes(lanes, [main + 'dictionary/DictionarySync.kt']).first,
    'Dictionary v6 schema must retain its adapter consumers')
  access_lanes, = select_lanes(lanes, [main + 'integrations/AccessSync.kt'])
  test_lanes(lanes, 'atlow.chemi.mymada.integrations.AccessSyncOfflineTest').each do |lane|
    check.call(access_lanes.include?(lane), 'Access subscription changes must retain native offline/wire checks')
  end
  check.call((access_lanes - sync_lanes).empty?, 'Shared runtime must retain every access subscription consumer')
  %w[Applicatio.kt helpers/MyFirebaseMessagingService.kt integrations/ChatSync.kt integrations/ChatContract.kt integrations/InputValidation.kt integrations/AccessRequestBackend.kt sync/AppSync.kt sync/ReplicaValues.kt].each do |source|
    chosen, = select_lanes(lanes, [main + source])
    check.call(chosen == lanes.reject { |lane| %w[admin ui-android].include?(lane['module']) },
      'Application/FCM identity preservation must exercise every volunteer process')
    check.call(select_lanes(lanes, [main + source, 'unknown.kt']).first == lanes,
      'Startup mappings must preserve unknown-path fallback')
  end
  %w[integrations/ChatSync.kt integrations/ChatModel.kt integrations/ChatContract.kt integrations/ChatScreen.kt integrations/ChatDelivery.kt].each do |source|
    chosen, = select_lanes(lanes, [main + source])
    HOST_LANES.fetch('contactChatActivity').each do |name|
      check.call(chosen.select { |lane| lane['case'] == name } == lanes.select { |lane| lane['case'] == name },
        "Chat adapter lost consumer #{name}")
    end
    check.call((chosen - sync_lanes).empty?, 'Shared Syncular runtime must cover every chat adapter consumer')
  end
  %w[values values-en values-iw].each do |locale|
    chosen, = select_lanes(lanes, ["apps/mymada/src/main/res/#{locale}/chat.xml"])
    HOST_LANES.fetch('contactChatActivity').each do |name|
      check.call(chosen.any? { |lane| lane['case'] == name }, "Chat delivery labels lost consumer #{name}")
    end
  end
  check.call(%w[integrations-platform home-and-integrations].all? { |name| sync_lanes.any? { |lane| lane['case'] == name } },
    'Native bridge must exercise its MyMada consumers')
  check.call(select_lanes(lanes, bridge + [main + 'oxygen/OxygenScreen.kt']).first ==
    lanes.select { |lane| sync_lanes.include?(lane) || oxygen.include?(lane) },
    'Native bridge must not hide other app changes')
  check.call(select_lanes(lanes, bridge + ['settings.gradle']).first == lanes,
    'Native bridge must not hide shared build changes')
  check.call(select_lanes(lanes, ['packages/unknown/library.kt']).first == lanes,
    'Unknown packages must retain full fallback')
  backend = %w[services/backend/src/index.ts services/notifications/src/index.ts services/dictionary-ai/src/index.ts .github/workflows/dictionary-ai.yml services/alerts/src/index.ts .github/workflows/alerts.yml packages/db/src/queries/chat.ts
    packages/common/src/activation.ts packages/notification-types/src/index.ts .github/workflows/notifications.yml
    package.json pnpm-lock.yaml pnpm-workspace.yaml .nvmrc .oxfmtrc.json .oxlintrc.json scripts/lint-rules.mjs .github/workflows/backend.yml]
  check.call(select_lanes(lanes, backend).first.empty? && !android_required?(backend + ['README.md']),
    'Backend-only changes must skip every Android job')
  check.call(select_lanes(lanes, backend + [main + 'oxygen/OxygenScreen.kt']).first == oxygen &&
    android_required?(backend + [main + 'oxygen/OxygenScreen.kt']), 'Backend must not hide mixed app changes')
  [nil, [], ['README.md'], backend + ['settings.gradle'], backend + ['unknown.txt']].each do |paths|
    check.call(android_required?(paths), "Unexpected Android build exclusion: #{paths}")
  end
  check.call(android_required?(backend, full_reason: 'manual'), 'Full sweeps must still build Android')
  unit = 'apps/mymada/src/test/java/atlow/chemi/mymada/tools/apgar/ApgarScoreTest.kt'
  check.call(select_lanes(lanes, [unit]).first.empty?, 'JVM-test-only changes must not boot Android')
  check.call(select_lanes(lanes, [unit, main + 'oxygen/OxygenScreen.kt']).first == oxygen,
    'Unit tests must not hide an affected UI change')
  check.call(oxygen.map { |lane| [lane['api'], lane['case']] }.sort ==
    [[37, 'oxygen-hebrew'], [37, 'platform-alone'], [37, 'tools-ui']],
    'Oxygen must use primary EN/HE batches, without legacy functional duplication')
  legacy = lanes.find { |lane| lane['case'] == 'legacy-ui' }
  check.call(legacy && legacy['api'] == 24 && legacy.fetch('tests').split(',').sort ==
    %w[atlow.chemi.mymada.dictionary.DictionarySyncTest
       atlow.chemi.mymada.helpers.SharedHelpersTest#xmlInputConstructorsAndStaticBridgesRetainBehavior
       atlow.chemi.mymada.tools.vitals.VitalsScreenTest#captionAndTintMetrics].sort,
    'Legacy UI batch must contain only reviewed compatibility methods')
  check.call(lanes.none? { |lane| %w[vitals-aosp vitals-google-4k].include?(lane['case']) },
    'Historical diagnostic images must not add routine device boots')
  mixed, = select_lanes(lanes, ['README.md', main + 'oxygen/OxygenScreen.kt'])
  check.call(mixed == oxygen, 'Docs must not hide code changes')
  %w[apps/mymada/build.gradle settings.gradle .github/android-lanes.yml .github/scripts/emulator-smoke.sh apps/mymada/src/main/AndroidManifest.xml apps/mymada/src/main/res/values/strings.xml unknown.txt].each do |path|
    check.call(select_lanes(lanes, [path]).first == lanes, "Unsafe fallback: #{path}")
  end
  check.call(select_lanes(lanes, []).first == lanes, 'Empty diff must run full coverage')
  check.call(select_lanes(lanes, nil).first == lanes, 'Missing diff must run full coverage')
  check.call(select_lanes(lanes, ['README.md'], full_reason: 'manual').first == lanes, 'Manual full override')
  test = 'apps/mymada/src/androidTest/java/atlow/chemi/mymada/calls/NotificationPermissionTest.kt'
  check.call(select_lanes(lanes, [test]).first.count { |lane| lane['case'].start_with?('notification-') } == 4, 'Method-selected test variants lost')
  unknown = 'apps/mymada/src/androidTest/java/atlow/chemi/mymada/NewTest.kt'
  check.call(select_lanes(lanes, [unknown]).first == lanes, 'Unassigned test must run full coverage')
  expanded = lanes + [{'api' => 37, 'case' => 'new-unmapped-lane'}]
  check.call(select_lanes(expanded, [main + 'oxygen/OxygenScreen.kt']).first == expanded, 'New lanes must not silently disappear')

  check.call(select_lanes(lanes, [main + 'oxygen/OxygenScreen.kt', 'apps/mymada/src/main/AndroidManifest.xml']).first == lanes,
    'Mixed global and feature changes must retain full fallback')

  GitFixture.open('lane-diff') do |dir, repo|
    base = repo.commit_file('old name.kt', message: 'base')
    File.rename(File.join(dir, 'old name.kt'), File.join(dir, 'new name.kt'))
    head = repo.commit('rename', '.')
    check.call(changed_paths(base, head, dir).sort == ['new name.kt', 'old name.kt'], 'Rename paths lost')
    event = {'before' => base, 'after' => head}
    check.call(event_diff('push', event, dir, verified_base: ->(*) { base }) == [base, head, changed_paths(base, head, dir)],
      'Master push must compare its verified commit')
    [base, '0' * 40, '--all'].each do |invalid|
      begin
        event_diff('push', {'before' => head, 'after' => invalid}, dir)
        raise 'Unsafe push accepted'
      rescue RuntimeError => error
        raise if error.message == 'Unsafe push accepted'
      end
    end
    repo.git('checkout', '-qb', 'base-moved', base)
    pr_base = repo.commit_file('base-only.kt', 'base change', message: 'base moved')
    check.call(changed_paths(pr_base, head, dir).sort == ['new name.kt', 'old name.kt'], 'PR merge-base comparison changed')
    pr = {'pull_request' => {'base' => {'sha' => pr_base}, 'head' => {'sha' => head}}}
    check.call(event_diff('pull_request', pr, dir).last.sort == ['new name.kt', 'old name.kt'],
      'Stack-parent PR event must retain merge-base semantics')
    # Exercise the actual CLI/report path without external API access.
    FileUtils.mkdir_p(File.join(dir, '.github'))
    FileUtils.cp_r('.github/android-lanes', File.join(dir, '.github'))
    file = 'apps/mymada/src/main/java/atlow/chemi/mymada/oxygen/OxygenScreen.kt'
    push_head = repo.commit_file(file, '// fixture', message: 'oxygen change')
    payload = File.join(dir, 'event.json')
    File.write(payload, JSON.generate({'pull_request' => {'base' => {'sha' => pr_base}, 'head' => {'sha' => push_head}}}))
    env = {'GITHUB_EVENT_NAME' => 'pull_request', 'GITHUB_EVENT_PATH' => payload,
      'GITHUB_OUTPUT' => nil, 'GITHUB_STEP_SUMMARY' => nil}
    output, error, status = Open3.capture3(env, 'ruby', File.expand_path(__FILE__), chdir: dir)
    check.call(status.success?, "PR selector CLI failed: #{error}")
    report = JSON.parse(output)
    check.call(report.fetch('selected').sort == %w[api37/oxygen-hebrew api37/platform-alone api37/tools-ui],
      'PR CLI must report only affected primary batches and baseline')
    check.call(report.fetch('base') == pr_base && report.fetch('head') == push_head &&
      report.fetch('paths') == [file] && report.fetch('causes').first.fetch('lanes').sort == %w[api37/oxygen-hebrew api37/tools-ui],
      'PR report lost provenance or per-file causes')

    feature = '.github/android-lanes/example.yml'
    File.write(File.join(dir, feature), "sources:\n  Example.kt: [codeRequest]\n")
    parent = repo.commit('lane inventory', '.github/android-lanes')
    consumer = repo.commit_file(feature, "sources:\n  Example.kt: [MokedPage]\n", message: 'change consumer')
    File.write(payload, JSON.generate({'pull_request' => {'base' => {'sha' => parent},
      'head' => {'sha' => consumer}}}))
    output, error, status = Open3.capture3(env, 'ruby', File.expand_path(__FILE__), chdir: dir)
    check.call(status.success?, "Feature selector CLI failed: #{error}")
    expected = select_lanes(lanes, [main + 'codeRequest.kt', main + 'MokedPage.kt']).first
    check.call(JSON.parse(output)['selected'].sort == expected.map { |l| "api#{l['api']}/#{l['case']}" }.sort,
      'Mapping edits must include old and new consumers without a full run')
  end

  GitFixture.open('verified-base') do |dir, repo|
    legacy = repo.commit_file('README.md')
    verified = repo.commit_file('.github/scripts/component-ci.rb')
    home = 'apps/mymada/src/main/java/atlow/chemi/mymada/home/HomeActions.kt'
    canceled = repo.commit_file(home)
    backend = 'services/backend/src/index.ts'
    current = repo.commit_file(backend)
    repo.git('checkout', '--detach', legacy)
    unrelated = repo.commit_file('other-branch.txt')
    repo.git('checkout', '--detach', current)
    run = ->(sha, conclusion = 'success', event = 'push') {
      {'head_sha' => sha, 'conclusion' => conclusion, 'event' => event,
        'head_branch' => 'master', 'status' => 'completed'}
    }
    fetch = ->(page) { page == 1 ? [run.call(unrelated), run.call(current),
      run.call('f' * 40), run.call(canceled).merge('head_branch' => 'other'),
      run.call(canceled, 'cancelled'),
      run.call(canceled, 'failure'), run.call(canceled, 'success', 'workflow_dispatch'),
      run.call(canceled, 'success', 'pull_request')] : [run.call(verified)] }
    resolver = ->(head, directory) { verified_component_base(head, directory, fetch_page: fetch) }
    base, head, paths = event_diff('push', {'before' => canceled, 'after' => current}, dir,
      verified_base: resolver)
    check.call(base == verified && head == current && paths.sort == [home, backend].sort,
      'Backend push must carry canceled Android changes across history pages')
    check.call(android_required?(paths), 'Accumulated Android changes must require Android')
    backend_only = changed_paths(canceled, current, dir)
    check.call(!android_required?(backend_only), 'Verified Android baseline permits backend-only skip')
    [->(_) { [] }, ->(_) { [run.call(legacy)] }, ->(_) { raise 'API unavailable' }].each do |failure|
      begin
        verified_component_base(current, dir, fetch_page: failure)
        raise 'Unsafe baseline accepted'
      rescue RuntimeError => error
        raise if error.message == 'Unsafe baseline accepted'
        check.call(select_lanes(lanes, nil, full_reason: error.message).first == lanes &&
          android_required?(nil, full_reason: error.message), 'Baseline errors require full coverage')
      end
    end
  end

  jobs = YAML.load_file('.github/workflows/android-build.yml').fetch('jobs')
  build_commands = jobs.fetch('build').fetch('steps').map { |step| step['run'] }.compact.join("\n")
  emulator_commands = jobs.fetch('emulator').fetch('steps').map { |step| step['run'] }.compact.join("\n")
  %w[:admin:assembleDebug :admin:assembleDebugAndroidTest :admin:lintDebug :admin:lintRelease].each do |task|
    check.call(build_commands.include?(task), "Admin build/quality task missing: #{task}")
  end
  check.call(emulator_commands.include?(':admin:assembleDebugAndroidTest'),
    'Offline emulator setup must build the admin instrumentation APK')
  check.call(File.read('.github/scripts/emulator-smoke.sh').include?('admin) module_dir=apps/admin; target_package=atlow.mymadaadmin.debug ;;'),
    'Admin lane must collect results and diagnostics from its own package/module')
  %w[atlow.mymadaadmin.debug.test atlow.mymadaadmin.debug].each do |package|
    check.call(File.read('.github/scripts/reset-android-group.sh').include?(package),
      "Reusable emulator must remove admin fixture state: #{package}")
  end
  check.call(jobs.dig('selection-comment', 'needs') == 'plan' && jobs.dig('build', 'needs') == 'plan',
    'Selection reporting must start alongside the build, not after emulators')
  check.call(jobs.dig('selection-comment', 'if').include?('head.repo.full_name == github.repository'),
    'Early comments require a same-repository write token')
  check.call(jobs.dig('build', 'outputs', 'matrix') == '${{ needs.plan.outputs.matrix }}' &&
    jobs.dig('build', 'outputs', 'has_lanes') == '${{ needs.plan.outputs.has_lanes }}',
    'Emulators and the required check must use the published plan')
  gate = jobs.dig('required', 'steps', 0, 'run')
  [
    ['success', 'success', 'true', true], ['success', 'skipped', 'false', true],
    ['success', 'failure', 'true', false], ['failure', 'skipped', 'true', false],
    ['success', 'cancelled', 'true', false], ['success', 'skipped', 'true', false],
    ['cancelled', 'skipped', '', false], ['success', 'skipped', '', false]
  ].each do |build, emulator, has_lanes, expected|
    _, _, status = Open3.capture3({'PLAN_RESULT' => 'success', 'ANDROID_REQUIRED' => 'true',
      'BUILD_RESULT' => build, 'EMULATOR_RESULT' => emulator, 'HAS_LANES' => has_lanes}, 'bash', '-e', '-c', gate)
    check.call(status.success? == expected, "Required-check gate: #{[build, emulator, has_lanes]}")
  end
  [
    ['success', 'false', 'skipped', 'skipped', 'false', true],
    ['failure', 'false', 'skipped', 'skipped', 'false', false],
    ['success', '', 'skipped', 'skipped', 'false', false],
    ['success', 'false', 'failure', 'skipped', 'false', false],
    ['success', 'false', 'skipped', 'skipped', 'true', false]
  ].each do |plan, required, build, emulator, has_lanes, expected|
    _, _, status = Open3.capture3({'PLAN_RESULT' => plan, 'ANDROID_REQUIRED' => required,
      'BUILD_RESULT' => build, 'EMULATOR_RESULT' => emulator, 'HAS_LANES' => has_lanes}, 'bash', '-e', '-c', gate)
    check.call(status.success? == expected, 'Backend-only required-check gate must fail closed')
  end
  puts "Affected-lane selection, git diff and required-check tests passed (#{lanes.size} canonical lanes)"
end

if $PROGRAM_NAME == __FILE__
  lanes = LANES
  if ARGV == ['--self-test']
    self_test(lanes)
    exit
  end
  abort 'Usage: select-android-lanes.rb [--self-test|--paths [base]|--full]' unless
    [[], ['--full']].include?(ARGV) || (ARGV.first == '--paths' && ARGV.size <= 2)
  paths = nil
  base = head = nil
  full_reason = nil
  if ARGV.first == '--paths'
    paths = STDIN.read.split("\0")
    if ARGV[1]
      base, head = [ARGV[1], 'HEAD'].map do |ref|
        sha, _, status = Open3.capture3('git', 'rev-parse', '--verify', '--end-of-options', "#{ref}^{commit}")
        abort "Unknown revision: #{ref}" unless status.success?
        sha.strip
      end
    end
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
  changes = feature_changes(paths, base, head) unless full_reason
  changes ||= {}
  selected, reason = select_lanes(lanes, paths, full_reason: full_reason, changes: changes)
  android_required = android_required?(paths, full_reason: full_reason)
  reason = 'Backend-only change: Android build, JVM tests, lint and emulators omitted' unless android_required
  if ENV['GITHUB_EVENT_NAME'] == 'workflow_dispatch' && ENV['CACHE_ONLY'] == 'true'
    selected = []
    reason = 'Explicit cache-only dispatch: not an instrumentation acceptance run'
  end
  names = ->(items) { items.map { |lane| "api#{lane.fetch('api')}/#{lane.fetch('case')}" } }
  report = {base: base, head: head, reason: reason, android_required: android_required, paths: paths, selected: names.call(selected), omitted: names.call(lanes - selected)}
  report[:comparison] = ENV['GITHUB_EVENT_NAME'] == 'push' ?
    'Last verified Android workflow ancestor → current push; unavailable baseline means full coverage' :
    'PR merge-base or explicit full sweep'
  shards = android_shards(selected)
  report[:shards] = shards.map { |s| {name: s['case'], seconds: s['seconds'], groups: names.call(s['groups'])} }
  report[:baseline] = names.call(selected.select { |lane| lane['api'] == 37 && BASELINE.include?(lane.fetch('case')) })
  report[:causes] = (paths || []).map do |path|
    affected, why = select_lanes(lanes, [path], changes: changes)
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
      file.puts "matrix=#{JSON.generate({'include' => shards})}"
      file.puts "has_lanes=#{!selected.empty?}"
      file.puts "android_required=#{android_required}"
    end
  end
  if ENV['GITHUB_STEP_SUMMARY']
    File.open(ENV.fetch('GITHUB_STEP_SUMMARY'), 'a') do |file|
      file.puts "## Emulator lane selection\n\n#{selected.size}/#{lanes.size} test groups on #{shards.size} reusable emulator machines."
      # JSON quoting keeps filenames/reasons readable without treating them as markup.
      file.puts "\n```json\n#{JSON.pretty_generate(report)}\n```"
      file.puts "\nOmitted lanes are not test passes. Full coverage: dispatch Android build with cache_only=false."
    end
  end
end
