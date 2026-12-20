#!/usr/bin/env ruby
require 'json'

MARKER = '<!-- android-lane-selection -->'

def render(report, run_url)
  # Mermaid entity encoding prevents filenames from introducing graph syntax,
  # Markdown fences, HTML, or Mermaid directives.
  label = ->(text) { text.to_s.gsub(/[^a-zA-Z0-9 .\/:_-]/) { |char| "##{char.ord};" } }
  selected = report.fetch('selected')
  ids = selected.each_with_index.to_h { |name, index| [name, "l#{index}"] }
  graph = ['flowchart LR', '  changes["PR changes"]']
  selected.each { |name| graph << "  #{ids.fetch(name)}[\"#{label.call(name)}\"]" }
  baseline = report.fetch('baseline')
  unless baseline.empty?
    graph << '  changes --> smoke["Required smoke baseline"]'
    baseline.each { |name| graph << "  smoke --> #{ids.fetch(name)}" }
  end
  causes = report.fetch('causes')
  causes.each_with_index do |cause, index|
    graph << "  f#{index}[\"#{label.call(cause.fetch('path'))}\"]"
    graph << "  changes --> f#{index}"
    if cause.fetch('full')
      graph << "  f#{index} --> full[\"Full-suite fallback\"]"
    elsif cause.fetch('lanes').empty?
      graph << "  f#{index} --> docs[\"No detailed emulator lanes\"]"
    else
      cause.fetch('lanes').each { |name| graph << "  f#{index} --> #{ids.fetch(name)}" }
    end
  end
  if causes.any? { |cause| cause.fetch('full') } || (causes.empty? && !selected.empty?)
    graph << '  changes --> full["Full-suite fallback"]' if causes.empty?
    selected.each { |name| graph << "  full --> #{ids.fetch(name)}" }
  end
  report.fetch('shards', []).each_with_index do |shard, index|
    graph << "  s#{index}[\"#{label.call(shard.fetch('name'))}: one emulator\"]"
    shard.fetch('groups').each { |name| graph << "  #{ids.fetch(name)} --> s#{index}" }
  end
  # GitHub controls Mermaid's maxEdges; comments cannot raise it.
  diagram = if graph.count { |line| line.include?(' --> ') } >= 500
    'The file-to-test diagram exceeds GitHub’s rendering limit. See the workflow summary and **lane-selection** artifact for the complete mapping.'
  else
    "```mermaid\n#{graph.join("\n")}\n```\n\nArrows show file → test groups → emulator machines; smoke is added independently."
  end
  body = <<~MARKDOWN
    #{MARKER}
    ## Android emulator selection
    **#{selected.size} selected; #{report.fetch('omitted').size} omitted.** “Dirty” means selected for testing, not failed.
    #{report.key?('shards') ? "**#{report.fetch('shards').size} emulator machines**, reused across these test groups." : ''}

    Commit: `#{label.call(report.fetch('head'))}` · [Workflow run](#{run_url})

    #{label.call(report.fetch('reason'))}

    #{diagram}

    Omitted groups are not passes.
    Full paths, selection reasons and omissions are in the run’s **Emulator lane selection** summary and **lane-selection** artifact.
  MARKDOWN
  # GitHub caps comment bodies; the artifact retains the complete mapping.
  if body.bytesize > 60_000
    body = "#{MARKER}\n## Android emulator selection\n#{selected.size} selected; #{report.fetch('omitted').size} omitted.\nThe graph exceeds GitHub’s comment limit. See the [workflow run](#{run_url}) and its lane-selection artifact for the complete file-to-lane mapping.\n"
  end
  body
end

if ARGV == ['--self-test']
  fixture = {
    'head' => 'a' * 40, 'reason' => 'Affected', 'selected' => %w[api24/platform-alone api24/oxygen],
    'omitted' => ['api24/calls'], 'baseline' => ['api24/platform-alone'],
    'causes' => [{'path' => "bad\"]\n```<script>.kt", 'full' => false, 'lanes' => ['api24/oxygen']}]
  }
  body = render(fixture, 'https://github.com/example/repo/actions/runs/1')
  raise 'File attribution lost' unless body.include?('f0 --> l1') && body.include?('smoke --> l0')
  raise 'Unsafe filename' if body.include?('<script>') || body.include?("```<")
  fixture['shards'] = [{'name' => 'shard-24', 'groups' => fixture['selected']}]
  raise 'Machine reuse lost' unless render(fixture, '').include?('l1 --> s0') && render(fixture, '').include?('1 emulator machines')
  fixture['causes'][0]['full'] = true
  raise 'Fallback lost' unless render(fixture, '').include?('full --> l1')
  dense = fixture.merge('causes' => Array.new(250) { |i|
    { 'path' => "file#{i}.kt", 'full' => false, 'lanes' => ['api24/oxygen'] }
  })
  summary = render(dense, 'https://github.com/example/repo/actions/runs/1')
  raise 'Oversized graph must remain readable' if summary.include?('```mermaid')
  raise 'Oversized graph lost selection evidence' unless summary.include?('2 selected; 1 omitted') &&
    summary.include?('1 emulator machines') && summary.include?('rendering limit') &&
    summary.include?('lane-selection')
  fixture.merge!('selected' => [], 'baseline' => [], 'shards' => [], 'causes' => [{'path' => 'README.md', 'full' => false, 'lanes' => []}])
  raise 'Docs-only lost' unless render(fixture, '').include?('No detailed emulator lanes')
  puts 'Lane comment attribution, fallback, docs-only and escaping checks passed'
else
  abort 'Usage: render-lane-comment.rb REPORT RUN_URL' unless ARGV.size == 2
  puts render(JSON.parse(File.read(ARGV[0])), ARGV[1])
end
