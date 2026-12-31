require 'yaml'

# Unrelated pushes do not start Assets. Only yield to a revision that changes
# an input covered by this workflow's push filter.
workflow = YAML.load_file('.github/workflows/assets.yml')
paths = workflow.fetch('on', workflow[true]).fetch('push').fetch('paths')

def current_assets?(directory, validated, latest, paths)
  system('git', '-C', directory, 'diff', '--quiet', validated, latest, '--', *paths)
  raise 'Cannot compare validated assets with master' unless [0, 1].include?($?.exitstatus)
  $?.success?
end

if ARGV == ['--self-test']
  require_relative 'git-fixture'
  GitFixture.open('asset-revision') do |dir, repo|
    base = repo.commit_file('pnpm-lock.yaml')
    android = repo.commit_file('apps/admin/src/main/app.kt')
    raise 'Unrelated merge blocked sync' unless current_assets?(dir, base, android, paths)
    %w[public-assets/sub/file.pdf protected-assets/dispatch-v1.json services/backend/src/dispatch-config.ts].each do |path|
      changed = repo.commit_file(path)
      raise "Stale publication allowed for #{path}" if current_assets?(dir, android, changed, paths)
      android = changed
    end
  end
  exit
end

current = current_assets?('.', ENV.fetch('GITHUB_SHA'), 'FETCH_HEAD', paths)
puts '::notice::Asset inputs changed on master; leaving publication to the newer run.' unless current
File.open(ENV.fetch('GITHUB_OUTPUT'), 'a') { |file| file.puts "current=#{current}" }
