#!/usr/bin/env ruby
# Runs the pinned real C-ABI core on the host, without Android, Firebase or transport calls.
require 'fiddle/import'
require 'json'
require 'tmpdir'

abort 'Usage: ruby test-chat-subscriptions.rb /path/to/libsyncular.{dylib,so}' unless ARGV.size == 1
native = Module.new do
  extend Fiddle::Importer
  dlload File.expand_path(ARGV.fetch(0))
  extern 'void* syncular_client_new(const char*)'
  extern 'char* syncular_client_command(void*, const char*)'
  extern 'void syncular_free_string(char*)'
  extern 'void syncular_client_close(void*)'
end
schema = JSON.parse(File.read(File.expand_path('../../apps/mymada/src/main/assets/sync-schema.json', __dir__)))
uid = 'offline-native-fixture'
units = [{'owner_id' => uid}, {'room_id' => "installation:#{uid}"}]
claim = {'id' => '73506985-d5e1-4abc-a3d7-d7091fb8030e', 'owner_id' => uid,
  'kind' => 'claim', 'legacy_id' => 'offline-legacy-fixture'}

Dir.mktmpdir('chat-subscriptions') do |directory|
  3.times do |round|
    handle = native.syncular_client_new('{}')
    raise 'Native client creation failed' if handle.null?
    begin
      run = lambda do |method, params = {}|
        pointer = native.syncular_client_command(handle, JSON.generate({method: method, params: params}))
        begin
          JSON.parse(pointer.to_s)
        ensure
          native.syncular_free_string(pointer)
        end
      end
      call = lambda do |method, params = {}|
        response = run.call(method, params)
        raise response.fetch('error').fetch('code') if response['error']
        response.fetch('result')
      end
      call.call('create', {schema: schema, clientId: 'chat-subscription-regression',
        dbPath: File.join(directory, 'chat.db')})
      if round.zero?
        rejected = run.call('subscribe', {scopes: units.reduce({}, :merge)})
        raise 'Combined unrelated scopes must reproduce the original rejection' unless
          rejected.dig('error', 'code') == 'sync.invalid_subscription'
        raise 'Rejected subscription must not register a unit' unless call.call('units').fetch('units').empty?
        # Match startup's failure path: close, then recover the same database without deleting it.
        next
      end
      ids = call.call('subscribeMany', {units: units}).fetch('ids')
      raise 'Expected independent owner and room units' unless ids.size == 2 && ids.uniq.size == 2
      raise 'Repeated subscription must be idempotent' unless
        call.call('subscribeMany', {units: units}).fetch('ids') == ids &&
          call.call('units').fetch('units').size == 2
      ids.each_with_index do |id, index|
        raise 'Wrong native unit scopes' unless call.call('unit', {id: id}).fetch('unit').fetch('scopes') == units[index]
      end
      if round == 1
        call.call('mutate', {mutations: [{op: 'upsert', table: 'chat_commands', values: claim}]})
      end
      raise 'Claim must survive native database reopen' unless
        call.call('readRows', {table: 'chat_commands'}).fetch('rows').size == 1 &&
          call.call('pendingCommitIds').fetch('ids').size == 1
    ensure
      native.syncular_client_close(handle)
    end
  end
end
puts 'Real native chat subscription rejection, independent units and persisted claim regression passed'
