#!/usr/bin/env ruby
require_relative 'select-android-lanes'

if ARGV == ['--self-test']
  test = 'example.calls.RouteTest#delivery'
  raise 'package selection' unless assigned?({'packages' => 'example.calls'}, test)
  raise 'package boundary' if assigned?({'packages' => 'example.call'}, test)
  raise 'class exclusion' if assigned?({'packages' => 'example.calls', 'exclude' => 'example.calls.RouteTest'}, test)
  raise 'method selection' unless assigned?({'tests' => test}, test)
  raise 'sibling method leakage' if assigned?({'tests' => 'example.calls.RouteTest#other'}, test)
  raise 'unassigned test' if assigned?({'tests' => 'example.OtherTest'}, test)
  puts 'Assignment selection checks passed'
  exit
end
abort 'Usage: check-test-assignments.rb [--self-test]' unless ARGV.empty?

jobs = YAML.load_file('.github/android-lanes.yml').fetch('include')
tests = Dir['{apps/mymada,apps/admin,packages/ui-android}/src/androidTest/java/**/*.kt'].flat_map do |path|
  source = File.read(path)
  annotations = source.scan(/^\s*@(?:org\.junit\.)?Test\b/).length
  next [] if annotations.zero?
  methods = source.scan(/@(?:org\.junit\.)?Test\s+fun\s+(\w+)\s*\(/).flatten
  abort "Unsupported test declaration in #{path}; update the inventory parser" unless methods.length == annotations
  package = source[/^package\s+([\w.]+)/, 1]
  klass = File.basename(path, '.kt')
  abort "Unsupported test class in #{path}" unless package && source.match?(/\bclass\s+#{Regexp.escape(klass)}\b/)
  methods.map { |method| "#{package}.#{klass}##{method}" }
end
abort 'No instrumentation tests discovered' if tests.empty?
errors = []
jobs.each do |job|
  job.fetch('tests', '').split(',').each do |selector|
    unless tests.any? { |test| test == selector || test.split('#').first == selector }
      errors << "Unknown selector #{selector} in #{job['case']}"
    end
  end
end
tests.each do |test|
  owners = jobs.select { |job| assigned?(job, test) }
  expected_module = if test.start_with?('dev.mymada.ui.')
    'ui-android'
  elsif test.start_with?('atlow.mymadaadmin.')
    'admin'
  else
    'app'
  end
  errors << "Wrong instrumentation module: #{test}" unless owners.all? { |job| job.fetch('module', 'app') == expected_module }
  errors << "Unassigned: #{test}" if owners.empty?
  errors << "No primary API37 owner: #{test}" unless owners.any? { |job| job['api'] == 37 }
  puts "#{test}: #{owners.map { |job| "api#{job['api']}/#{job['case']}" }.join(', ')}"
end

# Required state variants cannot be satisfied by assigning the class once.
root = 'atlow.chemi.mymada.'
variants = []
%w[grant deny dismiss settings].each do |route|
  variants << [root + 'calls.NotificationPermissionTest#freshInstallPermissionRoute', 37, {'permission-route' => route}]
end
%w[grant deny].each do |route|
  variants << [root + 'MetronomePermissionTest#recreatedPromptStartsOnceAfterActualOsDecisionAndStillStops', 37, {'permission-route' => route}]
end
%w[true false].each do |grant|
  variants << [root + 'MetronomeNotificationTest#startStopAndNotificationControls', 37, {'grant-notifications' => grant}]
end
[24, 37].each do |api|
  variants << [root + 'settings.ExternalAudioDispatchTest#selectedExternalAudioDecodesAndDispatchesOnAlarmStream', api, {'external-audio' => true}]
  variants << [root + 'MetronomeCallVisualTest#captureProductionFixtures', api, {'language' => nil}] if api == 37
  (api == 24 ? %w[both] : %w[native rn both]).each do |listener|
    %w[calls.ListenerAccessTest#osBoundListenerPreservesRepeatedSourceNotifications calls.SummaryNotificationTest#osSummariesDoNotReplaceCallsButMeaningfulSummariesAndRepeatsStillAlert].each do |test|
      variants << [root + test, api, {'listeners' => listener, 'call-source' => true, 'overlay' => 'allow'}]
    end
  end
  tests.grep(/\.OverlayLifecycleTest#/).each do |test|
    variants << [test, api, {'overlay' => test.end_with?('#deniedOverlayStopsWithoutWindows') ? 'deny' : 'allow'}]
  end
  tests.grep(/\.MonitorLifecycleTest#/).each { |test| variants << [test, api, {'listeners' => 'native'}] }
end
variants << [root + 'oxygen.OxygenTest#editsTankAndRecreation', 37, {'language' => 'he'}]
variants << [root + 'tools.vitals.VitalsScreenTest#captionAndTintMetrics', 24, {}]
variants << [root + 'helpers.SharedHelpersTest#xmlInputConstructorsAndStaticBridgesRetainBehavior', 24, {}]
variants << [root + 'tools.pulse.PulseScreenTest#timerAndSingleBeepSurviveSwitchingToolsAndRecreatingTheOtherTool', 24, {}]
%w[
  integrations.IntegrationFieldErrorTest#hostRetainsSelectedLocaleAfterRecreation
  settings.AdvancedSettingsTest#delayFieldRetainsNativeGeometryInBothLanguages
  settings.DayNightSettingsTest#modeTitleUsesSharedPresentationInBothLanguages
  settings.ContractionRecoveryTest#recoveryDeleteAndEmptyDeleteUseSharedDialog
  ToolsBackNavigationTest#lockedLandscapeDrawerLeavesOnBack
  integrations.ActivationIntegrationTest#coldApprovalHasValidatedIntentAndCannotGrantFromPayloadAlone
].each { |test| [24, 37].each { |api| variants << [root + test, api, {}] } }
%w[
  integrations.ChatIntegrationTest#keyboardKeepsHeaderAndWholeSendVisibleWithoutWrites
  integrations.ChatIntegrationTest#recreationRetainsPendingSendAndPublishedChatLayout
  integrations.DispatchIntegrationTest#hostTabsFollowPagerAndRetainSelectionAfterRecreation
  integrations.ActivationIntegrationTest#requestValidationAndConfirmationSurviveRecreationWithoutSending
].each { |test| variants << [root + test, 37, {'language' => 'he'}] }
variants.each do |test, api, fields|
  unless jobs.any? { |job| job['api'] == api && assigned?(job, test) && fields.all? { |key, value| job[key] == value } }
    errors << "Missing variant: api#{api} #{test} #{fields}"
  end
end
abort errors.join("\n") unless errors.empty?
puts "Assigned #{tests.length} instrumentation methods and #{variants.length} required state/API variants across #{jobs.length} jobs. Runtime skips/passes require JUnit review."
