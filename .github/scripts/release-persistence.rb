#!/usr/bin/env ruby
require 'json'
require 'rexml/document'

KEY = 'contractions.session.v1'
ROW = {'number' => 1, 'start' => 1000, 'end' => 2000}

def fixture(kind)
  xml = REXML::Document.new('<map/>')
  root = xml.root
  {'oldU' => true, 'privacy' => true, 'Mapp' => false}.each do |key, value|
    root.add_element('boolean', {'name' => key, 'value' => value.to_s})
  end
  root.add_element('string', {'name' => 'lng'}).text = 'en'
  root.add_element('set', {'name' => 'Tools'}).add_element('string').text = kind == 'features' ? 'prot' : 'contrac'
  if kind == 'features'
    root.get_elements('boolean').find { |e| e.attributes['name'] == 'Mapp' }.attributes['value'] = 'true'
    {'realM' => true, 'pickedMoked' => true, 'win' => false, 'not' => true, 'Nsou' => false, 'Nvib' => false}.each do |key, value|
      root.add_element('boolean', {'name' => key, 'value' => value.to_s})
    end
    return xml.to_s
  end
  if kind == 'saved'
    saved = {'entries' => [ROW], 'reactNative' => false,
             'away' => {'wall' => (Time.now.to_f * 1000).to_i, 'elapsed' => 1, 'boot' => -1}}
    root.add_element('string', {'name' => KEY}).text = JSON.generate(saved)
  else
    row = kind == 'rn' ? ROW : ROW.merge('start' => '1970-01-01T00:00:01Z', 'end' => '1970-01-01T00:00:02Z')
    root.add_element('string', {'name' => 'contractList'}).text = JSON.generate([row])
    root.add_element('long', {'name' => 'contractLong', 'value' => '2000'})
    root.add_element('int', {'name' => 'contarctNum', 'value' => '1'})
  end
  xml.to_s
end

def check(text, kind)
  map = REXML::Document.new(text).root
  strings = map.get_elements('string').to_h { |e| [e.attributes['name'], e.text] }
  saved = JSON.parse(strings.fetch(KEY))
  raise 'Contraction data changed' unless saved.fetch('entries') == [ROW]
  raise 'Native/RN origin changed' unless saved.fetch('reactNative') == (kind == 'rn')
  # Read after a real pause: proves all three ContractionAway fields are written.
  away = saved.fetch('away')
  raise 'Departure fields lost' unless away.keys.sort == %w[boot elapsed wall] &&
    away.values.all? { |v| v.is_a?(Integer) } && away['wall'] > 0 && away['elapsed'] > 0
  unless kind == 'saved'
    raise 'Legacy backup changed' unless strings.fetch('migration.original.contractList') == strings.fetch('contractList')
    raise 'Legacy payload changed' unless JSON.parse(strings.fetch('contractList')).first.fetch('number') == 1
  end
  saved
end

case ARGV.first
when '--fixture'
  kind = ARGV.fetch(1)
  abort 'Unknown fixture' unless %w[native rn saved features].include?(kind)
  puts fixture(kind)
when '--check'
  puts JSON.pretty_generate(check(File.read(ARGV.fetch(1)), ARGV.fetch(2)))
when '--self-test'
  xml = fixture('saved')
  check(xml, 'saved')
  begin
    check(xml.sub('&quot;number&quot;:1', '&quot;number&quot;:2').sub('"number":1', '"number":2'), 'saved')
  rescue RuntimeError
    puts 'Persisted model/field and changed-data checks passed'
    exit
  end
  abort 'Changed data was accepted'
else
  abort 'Usage: release-persistence.rb --fixture KIND | --check XML KIND | --self-test'
end
