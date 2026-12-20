#!/usr/bin/env ruby
# Check the packaged apps, not just Gradle's intermediate asset directory.
abort 'Pass the MyMada and Admin APKs' unless ARGV.size == 2
ARGV.each do |apk|
  required = {
    'Android' => ['androidx.datastore:datastore-preferences-external-protobuf:', 'BSD-3-Clause'],
    'Apache-2.0' => ['Apache License'],
    'Syncular' => ['Carl Lerche', 'UNICODE LICENSE V3', 'Brian Smith', 'Community Data License Agreement'],
    'Google SDK - Kotlin' => ['Kotlin:', 'kotlin:'],
    'Protocol Buffers' => ['Copyright 2008 Google Inc.'],
    'Open Sans Hebrew' => ['Yanek Iontef']
  }
  if apk == ARGV.first
    required['OkHttp Public Suffix List'] = ['public_suffix_list.dat', 'Mozilla Public License']
    required['MaterialDateTimePicker-NOTICE'] = ['Wouter Dullaert']
    required['Google SDK - p2putils'] = ['p2putils:', 'END OF TERMS AND CONDITIONS']
  end
  required.each do |name, markers|
    body = IO.popen(['unzip', '-p', apk, "assets/licenses/#{name}.txt"], &:read)
    markers.each { |marker| abort "#{apk}: #{name} missing #{marker}" unless body.include?(marker) }
  end
end
