require 'json'
require 'open3'

WORKERS = %w[backend notifications dictionary-ai alerts].freeze
COMPONENTS = (WORKERS + ['syncular-android']).freeze

# Workflow-scoped: a green backend or PR run is not Android verification.
def verified_component_base(head, directory = '.', workflow: 'android-build.yml', fetch_page: nil)
  fetch_page ||= lambda do |page|
    repository = ENV.fetch('GITHUB_REPOSITORY')
    output, error, status = Open3.capture3('gh', 'api',
      "repos/#{repository}/actions/workflows/#{workflow}/runs?branch=master&event=push&status=success&per_page=100&page=#{page}")
    raise "Actions history unavailable: #{error}" unless status.success?
    JSON.parse(output).fetch('workflow_runs')
  end
  (1..10).each do |page|
    runs = fetch_page.call(page)
    runs.each do |run|
      next unless run['event'] == 'push' && run['head_branch'] == 'master' &&
        run['conclusion'] == 'success' && run['status'] == 'completed'
      sha = run.fetch('head_sha')
      next unless sha.match?(/\A[0-9a-f]{40,64}\z/) && sha != head
      next unless system('git', '-C', directory, 'merge-base', '--is-ancestor', sha, head,
        out: File::NULL, err: File::NULL)
      # Bootstrap with full coverage: pre-fix runs did not carry canceled work.
      next unless system('git', '-C', directory, 'cat-file', '-e',
        "#{sha}:.github/scripts/component-ci.rb", out: File::NULL, err: File::NULL)
      return sha
    end
    break if runs.empty?
  end
  raise "No completed #{workflow} ancestor found in available run history"
end

def component_paths_required?(component, paths)
  paths.any? do |path|
    shared = path == '.github/scripts/component-ci.rb'
    tooling = %w[package.json pnpm-lock.yaml pnpm-workspace.yaml .nvmrc .oxfmtrc.json .oxlintrc.json
                 scripts/lint-rules.mjs].include?(path)
    case component
    when *WORKERS
      shared || tooling || path.start_with?("services/#{component}/", 'packages/common/') ||
        (component != 'dictionary-ai' && path.start_with?('packages/db/')) ||
        (component == 'backend' && path == 'services/dictionary-ai/provision.ts') ||
        (component == 'alerts' && path.start_with?('services/notifications/providers/')) ||
        path.start_with?('packages/notification-types/') ||
        path == ".github/workflows/#{component}.yml"
    when 'syncular-android'
      shared || path.start_with?('packages/syncular-android/', 'gradle/') ||
        %w[build.gradle settings.gradle gradle.properties gradlew gradlew.bat
           .github/workflows/syncular-android.yml .github/scripts/install-sdk.sh].include?(path)
    else
      raise "Unknown component: #{component}"
    end
  end
end

def component_plan(component, event_name, head, directory = '.', resolver: method(:verified_component_base))
  report = {component: component, head: head, base: nil, paths: nil, required: true}
  unless event_name == 'push'
    return report.merge(reason: 'Full component work for PR/manual execution')
  end
  begin
    base = resolver.call(head, directory, workflow: "#{component}.yml")
    # A failed deployment may already have changed production. Even a later
    # source revert must redeploy; an endpoint-only diff would hide that work.
    paths, error, status = Open3.capture3('git', '-C', directory, 'log',
      '--format=', '--diff-merges=first-parent', '--name-only', '--no-renames', '-z', "#{base}..#{head}", '--')
    raise "Diff unavailable: #{error}" unless status.success?
    paths = paths.split("\0").reject(&:empty?).uniq
    report.merge(base: base, paths: paths, required: component_paths_required?(component, paths),
      reason: 'Accumulated changes since completed component workflow')
  rescue StandardError => error
    report.merge(reason: "Full component work: #{error.message}")
  end
end

def require_current_release!(expected, actual)
  raise 'Superseded release revision; unfinished work remains for a newer run' unless
    expected.match?(/\A[0-9a-f]{40,64}\z/) && expected == actual
end

def component_ci_self_test
  require_relative 'git-fixture'
  require 'yaml'
  check = ->(condition, message) { raise message unless condition }
  check.call(!component_paths_required?('backend', ['protected-assets/dispatch-v1.json', '.github/workflows/assets.yml']),
    'Asset-only changes must not deploy the backend')
  GitFixture.open('component-ci') do |dir, repo|
    baseline = repo.commit_file('.github/scripts/component-ci.rb')
    backend = repo.commit_file('services/backend/src/index.ts')
    repo.commit_file('services/notifications/src/index.ts')
    repo.commit_file('services/dictionary-ai/src/index.ts')
    repo.commit_file('services/alerts/src/index.ts')
    syncular = repo.commit_file('packages/syncular-android/build.gradle')
    head = repo.commit_file('docs/example.md')
    completed = {'event' => 'push', 'head_branch' => 'master', 'status' => 'completed',
      'conclusion' => 'success', 'head_sha' => baseline}
    requested = []
    resolver = lambda do |sha, directory, workflow:|
      requested << workflow
      verified_component_base(sha, directory, workflow: workflow,
        fetch_page: ->(_) { [completed.merge('head_sha' => syncular, 'conclusion' => 'failure'), completed] })
    end
    COMPONENTS.each do |component|
      report = component_plan(component, 'push', head, dir, resolver: resolver)
      check.call(report[:required] && report[:base] == baseline,
        "#{component}: failed release must carry work across a docs-only push")
      check.call(requested.last == "#{component}.yml", 'Baseline must be workflow-scoped')
      caught_up = component_plan(component, 'push', head, dir,
        resolver: ->(*, **) { syncular })
      check.call(!caught_up[:required], 'Completed releases permit unrelated-push skip')
      fallback = component_plan(component, 'push', head, dir,
        resolver: ->(*, **) { raise 'API failure' })
      check.call(fallback[:required] && fallback[:base].nil?, 'API failure must run full component')
      manual = component_plan(component, 'workflow_dispatch', head, dir,
        resolver: ->(*, **) { raise 'Manual run must not query baseline' })
      check.call(manual[:required], 'Manual retry must run component')
    end
    check.call(!component_plan('syncular-android', 'push', backend, dir,
      resolver: ->(*, **) { baseline })[:required], 'Backend changes must not require Syncular')
    check.call(!component_plan('backend', 'push', syncular, dir,
      resolver: ->(*, **) { backend })[:required], 'Syncular changes must not require backend')
    repo.git('rm', 'services/backend/src/index.ts')
    reverted = repo.commit('revert failed backend release')
    check.call(component_plan('backend', 'push', reverted, dir,
      resolver: ->(*, **) { baseline })[:required],
      'A source revert must recover potentially partial deployment side effects')
    require_current_release!(head, head)
    begin
      require_current_release!(backend, head)
      raise 'Stale release accepted'
    rescue RuntimeError => error
      raise if error.message == 'Stale release accepted'
    end
  end
  COMPONENTS.each do |component|
    config = YAML.load_file(".github/workflows/#{component}.yml")
    triggers = config.fetch('on', config[true])
    if component != 'syncular-android'
      WORKERS.each do |other|
        ["services/#{other}/src/index.ts", ".github/workflows/#{other}.yml"].each do |path|
          expected = component == other
          check.call(component_paths_required?(component, [path]) == expected &&
            triggers.dig('pull_request', 'paths').any? { |glob| File.fnmatch?(glob, path) } == expected,
            "#{path} must only trigger #{other}")
        end
      end
      queue = 'services/dictionary-ai/provision.ts'
      provider = 'services/notifications/providers/index.ts'
      uses_provider = %w[notifications alerts].include?(component)
      check.call(component_paths_required?(component, [provider]) == uses_provider &&
        triggers.dig('pull_request', 'paths').any? { |glob| File.fnmatch?(glob, provider) } == uses_provider,
        'Only Notifications and Alerts share provider transports')
      dictionary = %w[backend dictionary-ai].include?(component)
      check.call(component_paths_required?(component, [queue]) == dictionary &&
        triggers.dig('pull_request', 'paths').any? { |glob| File.fnmatch?(glob, queue) } == dictionary,
        'Only the dictionary producer and consumer share queue provisioning')
      packages = %w[packages/common packages/notification-types]
      packages << 'packages/db' unless component == 'dictionary-ai'
      packages.each do |package|
        check.call(triggers.dig('pull_request', 'paths').include?("#{package}/**") &&
          component_paths_required?(component, ["#{package}/package.json"]),
          "#{package} must check #{component} on PR and push")
      end
      %w[.oxfmtrc.json .oxlintrc.json scripts/lint-rules.mjs].each do |path|
        check.call(triggers.dig('pull_request', 'paths').include?(path) && component_paths_required?(component, [path]),
          "#{path} must check #{component} on PR and push")
      end
    end
    check.call(!triggers.fetch('push').key?('paths'), 'Every master push must plan unfinished work')
    jobs = config.fetch('jobs')
    if WORKERS.include?(component)
      check.call(jobs.dig('deploy', 'needs') == 'check' &&
        jobs.dig('deploy', 'concurrency', 'group') == "#{component}-production",
        "#{component} must own its checks and deployment lock")
    end
    build = component == 'syncular-android' ? 'build' : 'check'
    release = component == 'syncular-android' ? 'publish' : 'deploy'
    check.call(jobs.dig(build, 'needs') == 'plan' &&
      jobs.dig(build, 'if') == "needs.plan.outputs.required == 'true'", 'Build must obey plan')
    check.call(jobs.dig(release, 'concurrency', 'cancel-in-progress') == false,
      'Release lock must not cancel side effects')
    steps = jobs.fetch(release).fetch('steps')
    guard = steps.index { |s| s['run'] == 'ruby .github/scripts/component-ci.rb --require-current' }
    effect = steps.index { |s| s['name'] == (release == 'deploy' ? 'Deploy production Worker' : 'Publish tested content-addressed bundle') }
    check.call(guard && effect && guard < effect, 'Stale guard must precede release side effects')
    check.call(component_paths_required?(component, ['.github/scripts/component-ci.rb']),
      'Shared planner changes must verify every component')
  end
  asset_workflow = YAML.load_file('.github/workflows/assets.yml')
  backend_env = YAML.load_file('.github/workflows/backend.yml').dig('jobs', 'deploy', 'env')
  check.call(backend_env.fetch('ENABLE_DICTIONARY_AI') == "${{ vars.ENABLE_DICTIONARY_AI || 'true' }}",
    'Production must enable dictionary reviews unless explicitly disabled')
  check.call(backend_env.fetch('ADMIN_INVITATION_LINK_URL') ==
    "${{ vars.ADMIN_INVITATION_LINK_URL || format('{0}/admin-invite', vars.BACKEND_URL) }}",
    'Production invitations must default to the existing backend landing route')
  check.call(backend_env.fetch('ADMIN_APP_SHA256_CERT_FINGERPRINTS') ==
    '${{ vars.ADMIN_APP_SHA256_CERT_FINGERPRINTS }}',
    'Configured admin App Link certificates must reach the Worker deployment')
  asset_triggers = asset_workflow.fetch('on', asset_workflow[true])
  %w[pull_request push].each do |event|
    paths = asset_triggers.fetch(event).fetch('paths')
    check.call(%w[public-assets/** protected-assets/** services/backend/src/dispatch-config.ts].all? { |path| paths.include?(path) },
      'Assets workflow must validate both asset families and schema changes')
  end
  assets = asset_workflow.fetch('jobs').fetch('sync')
  check.call(assets.fetch('needs') == 'validate' &&
    assets.fetch('if').include?('github.event.pull_request.head.repo.full_name == github.repository'),
    'Asset publication must require validation; preview must exclude forks')
  check.call(assets.fetch('environment').include?("'r2-preview' || 'r2-production'"),
    'Protected assets must use asset environments')
  commands = assets.fetch('steps').last.fetch('run')
  check.call(commands.include?('flags+=(--dry-run)') &&
    commands.include?('if [[ "$PREVIEW" != true ]]') &&
    commands.include?('--include /dispatch-v1.json'),
    'Preview must dry-run; publication must select only the configuration')
  puts 'Component baseline, release retry, isolation and workflow checks passed'
end

if $PROGRAM_NAME == __FILE__
  if ARGV == ['--self-test']
    component_ci_self_test
    exit
  end
  if ARGV == ['--require-current']
    output, error, status = Open3.capture3('gh', 'api',
      "repos/#{ENV.fetch('GITHUB_REPOSITORY')}/git/ref/heads/master", '--jq', '.object.sha')
    abort "Cannot verify release head: #{error}" unless status.success?
    require_current_release!(ENV.fetch('GITHUB_SHA'), output.strip)
    exit
  end
  component = ARGV.fetch(0)
  abort 'Unknown component' unless COMPONENTS.include?(component)
  report = component_plan(component, ENV.fetch('GITHUB_EVENT_NAME'), ENV.fetch('GITHUB_SHA'))
  json = JSON.pretty_generate(report)
  puts json
  File.write('component-selection.json', json + "\n")
  File.open(ENV.fetch('GITHUB_OUTPUT'), 'a') { |file| file.puts "required=#{report.fetch(:required)}" } if ENV['GITHUB_OUTPUT']
  File.open(ENV.fetch('GITHUB_STEP_SUMMARY'), 'a') { |file| file.puts "## Component selection\n\n```json\n#{json}\n```" } if ENV['GITHUB_STEP_SUMMARY']
end
