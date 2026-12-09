#!/usr/bin/env ruby
require 'rexml/document'

def node_for(xml, attribute, text)
  nodes = REXML::Document.new(xml).get_elements('//node').select do |node|
    node.attributes[attribute].to_s.include?(text) && node.attributes['enabled'] != 'false'
  end
  nodes.find { |node| node.attributes[attribute] == text } || nodes.first
end

def center(node)
  bounds = node.attributes['bounds'].to_s.match(/\A\[(\d+),(\d+)\]\[(\d+),(\d+)\]\z/)
  raise 'Missing bounds' unless bounds
  left, top, right, bottom = bounds.captures.map(&:to_i)
  raise 'Empty control bounds' unless right > left && bottom > top
  [(left + right) / 2, (top + bottom) / 2]
end

def single_checked_switch(xml)
  nodes = REXML::Document.new(xml).get_elements('//node').select do |node|
    node.attributes['checkable'] == 'true' && node.attributes['checked'] == 'true' &&
      node.attributes['enabled'] != 'false' && node.attributes['class'].to_s.end_with?('Switch')
  end
  raise "Expected one checked switch, found #{nodes.size}" unless nodes.size == 1
  nodes.first
end

if ARGV == ['--self-test']
  xml = '<hierarchy><node text="Zoom in" enabled="true" bounds="[10,20][30,60]"/></hierarchy>'
  raise 'Wrong control center' unless center(node_for(xml, 'text', 'Zoom')) == [20, 40]
  raise 'Missing control accepted' if node_for(xml, 'text', 'missing')
  send = '<hierarchy><node text="Send to dispatch" bounds="[0,0][100,50]"/><node text="Send" bounds="[0,100][100,150]"/></hierarchy>'
  raise 'Send matched screen title' unless center(node_for(send, 'text', 'Send')) == [50, 125]
  switch = '<node class="android.widget.Switch" checkable="true" checked="true" enabled="true" bounds="[10,20][30,60]"/>'
  raise 'Wrong switch center' unless center(single_checked_switch("<hierarchy>#{switch}</hierarchy>")) == [20, 40]
  ['', switch + switch].each do |nodes|
    rejected = false
    begin
      single_checked_switch("<hierarchy>#{nodes}</hierarchy>")
    rescue RuntimeError
      rejected = true
    end
    raise 'Missing or ambiguous switch accepted' unless rejected
  end
  puts 'Accessibility node selection and coordinates passed'
elsif ARGV.first == '--single-checked-switch' && ARGV.size == 2
  puts center(single_checked_switch(File.read(ARGV[1]))).join(' ')
else
  mode, file, attribute, text = ARGV
  abort 'Usage: release-ui.rb --has|--tap XML ATTRIBUTE TEXT' unless %w[--has --tap].include?(mode) && text && !text.empty?
  node = node_for(File.read(file), attribute, text)
  exit 1 unless node
  puts center(node).join(' ') if mode == '--tap'
end
