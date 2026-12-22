require 'fileutils'
require 'open3'
require 'tmpdir'

class GitFixture
  def self.open(prefix)
    Dir.mktmpdir(prefix) { |dir| yield dir, new(dir) }
  end

  def initialize(dir)
    @dir = dir
    git('init', '-q')
  end

  def git(*args)
    output, error, status = Open3.capture3('git', '-C', @dir, '-c', 'user.name=CI test',
      '-c', 'user.email=ci@example.invalid', *args)
    raise error unless status.success?
    output.strip
  end

  def commit(message, *paths)
    git('add', '-A', '--', *paths) unless paths.empty?
    git('commit', '-qm', message)
    git('rev-parse', 'HEAD')
  end

  def commit_file(path, contents = 'fixture', message: path)
    file = File.join(@dir, path)
    FileUtils.mkdir_p(File.dirname(file))
    File.write(file, contents)
    commit(message, path)
  end
end
