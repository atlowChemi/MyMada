require 'json'

# One-off acceptance branch only; never part of routine affected selection.
root = 'atlow.chemi.mymada.'
groups = %w[1.0 1.5].product(%w[0 1]).map do |font, rotation|
  {'api' => 24, 'image' => '24', 'target' => 'google_apis',
   'case' => "calculators-font#{font.delete('.')}-rotation#{rotation}",
   'font' => font, 'rotation' => rotation,
   'tests' => %w[tools.apgar.ApgarScreenTest tools.glasgow.GlasgowScreenTest].map { |t| root + t }.join(',')}
end
%w[1.0 1.5 2.0].each do |font|
  groups << {'api' => 24, 'image' => '24', 'target' => 'google_apis',
             'case' => "settings-font#{font.delete('.')}", 'font' => font, 'rotation' => '0',
             'overlay' => 'allow',
             'tests' => %w[settings.NotificationSettingsTest settings.AdvancedSettingsTest settings.SoundSettingsTest].map { |t| root + t }.join(',')}
end
shard = {'api' => 24, 'image' => '24', 'target' => 'google_apis', 'case' => 'acceptance-visuals', 'groups' => groups}
File.write('lane-selection.json', JSON.pretty_generate({purpose: 'one-off matched visual acceptance', source: ENV['GITHUB_SHA'], groups: groups}))
File.open(ENV.fetch('GITHUB_OUTPUT'), 'a') do |out|
  out.puts "matrix=#{JSON.generate({'include' => [shard]})}"
  out.puts 'has_lanes=true'
end
