require 'json'
require 'open3'

# Workflow-scoped: a green backend or PR run is not Android verification.
def android_verified_base(head, directory = '.', fetch_page: nil)
  fetch_page ||= lambda do |page|
    repository = ENV.fetch('GITHUB_REPOSITORY')
    output, error, status = Open3.capture3('gh', 'api',
      "repos/#{repository}/actions/workflows/android-build.yml/runs?branch=master&event=push&status=success&per_page=100&page=#{page}")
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
        "#{sha}:.github/scripts/android-verified-base.rb", out: File::NULL, err: File::NULL)
      return sha
    end
    break if runs.empty?
  end
  raise 'No verified Android ancestor found in available run history'
end
