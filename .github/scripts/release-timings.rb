#!/usr/bin/env ruby
require 'json'

def summarize(samples)
  values = samples.map do |text|
    raise 'Activity did not launch successfully' unless text.match?(/^Status: ok\r?$/) && !text.include?('Warning:')
    match = text.match(/^TotalTime: (\d+)\r?$/)
    raise 'Missing ActivityManager TotalTime' unless match
    Integer(match[1])
  end
  raise 'Need five measured launches' unless values.size == 5
  sorted = values.sort
  mean = values.sum.to_f / values.size
  {samples_ms: values, median_ms: sorted[2], min_ms: sorted.first, max_ms: sorted.last,
   mean_ms: mean, population_stddev_ms: Math.sqrt(values.sum { |v| (v - mean)**2 } / values.size)}
end

if ARGV == ['--self-test']
  samples = [10, 20, 30, 40, 50].map { |v| "Status: ok\nTotalTime: #{v}\n" }
  result = summarize(samples)
  raise 'Incorrect statistics' unless result[:median_ms] == 30 && (result[:population_stddev_ms] - Math.sqrt(200)).abs < 0.001
  ["Status: ok\n", "Status: timeout\nTotalTime: 10\n", "Status: ok\nWarning: Activity not started\nTotalTime: 0\n"].each do |invalid|
    begin
      summarize([invalid] * 5)
    rescue RuntimeError
      next
    end
    raise 'Invalid launch accepted'
  end
  puts 'Launch timing statistics and unsuccessful-launch rejection passed'
else
  directory = ARGV.fetch(0)
  puts JSON.pretty_generate(%w[home settings].to_h do |route|
    [route, summarize((1..5).map { |i| File.read("#{directory}/#{route}-#{i}.txt") })]
  end)
end
