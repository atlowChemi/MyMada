#!/usr/bin/env ruby
require 'json'

# Test groups describe coverage; shards describe machines. Font/language and app
# state are reset between groups, so only the system image constrains packing.
def android_shards(groups, max_shards: 6, target_seconds: 1200)
  return [] if groups.empty?
  images = groups.group_by { |g| g.values_at('api', 'image', 'target', 'page-size').map(&:to_s) }.sort.to_h
  raise 'More device images than shard slots' if images.size > max_shards
  cost = ->(g) { Integer(g.fetch('seconds', 120)) }
  raise 'Invalid group duration' unless groups.all? { |g| cost.call(g).positive? }
  slots = images.transform_values { 1 }
  while slots.values.sum < max_shards
    candidates = images.keys.select do |image|
      slots[image] < images[image].size &&
        images[image].sum { |g| cost.call(g) }.fdiv(slots[image]) > target_seconds
    end
    break if candidates.empty?
    image = candidates.max_by { |key| images[key].sum { |g| cost.call(g) }.fdiv(slots[key]) }
    slots[image] += 1
  end
  images.flat_map do |image, members|
    bins = Array.new(slots[image]) { [] }
    members.sort_by { |g| [-cost.call(g), g.fetch('case')] }.each do |group|
      bins.min_by { |bin| bin.sum { |g| cost.call(g) } } << group
    end
    bins.map.with_index do |bin, index|
      bin.first.slice('api', 'image', 'target', 'page-size').merge(
        'case' => "shard-#{image[0]}-#{image[2].tr('_', '-')}-#{index + 1}",
        'groups' => bin,
        'seconds' => bin.sum { |g| cost.call(g) },
        'call-source' => bin.any? { |g| g['call-source'] == true }
      )
    end
  end
end

if ARGV == ['--self-test'] && $PROGRAM_NAME == __FILE__
  groups = (1..40).map do |i|
    {'api' => i <= 10 ? 24 : 37, 'image' => i <= 10 ? '24' : '37.0',
     'target' => 'google_apis', 'case' => "group-#{i}", 'seconds' => 150 + i}
  end
  shards = android_shards(groups)
  raise 'Machine cap lost' unless shards.size <= 6
  raise 'Group lost or repeated' unless shards.flat_map { |s| s['groups'] }.sort_by { |g| g['case'] } == groups.sort_by { |g| g['case'] }
  raise 'Images mixed' unless shards.all? { |s| s['groups'].all? { |g| g['api'] == s['api'] && g['image'] == s['image'] } }
  raise 'Nondeterministic packing' unless shards == android_shards(groups.reverse)
  raise 'Small change over-sharded' unless android_shards(groups.first(2)).size == 1
  raise 'Empty change boots devices' unless android_shards([]).empty?
  legacy = groups.first.merge('call-source' => true)
  raise 'Fixture preparation lost' unless android_shards([legacy]).first['call-source']
  puts 'Shard packing: bounded machines, exact coverage, compatible images, deterministic packing'
end
