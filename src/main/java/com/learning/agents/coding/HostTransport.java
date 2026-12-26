package com.learning.agents.coding;

import com.learning.agents.fakes.CodeHostService;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.errors.NotSupportedException;
import org.eclipse.jgit.errors.TransportException;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.BasePackPushConnection;
import org.eclipse.jgit.transport.FetchConnection;
import org.eclipse.jgit.transport.PackTransport;
import org.eclipse.jgit.transport.PushConnection;
import org.eclipse.jgit.transport.Transport;
import org.eclipse.jgit.transport.URIish;

/**
 * A JGit transport that pushes into the fake code host's receive-pack through in-memory pipes, so
 * the host's rules (protected branches, no force, no delete) apply where the push lands. It is
 * never registered with JGit and is created only by {@link GitRepo}: no URL a model supplies can
 * select it, and it cannot fetch.
 */
final class HostTransport extends Transport implements PackTransport {

  private final CodeHostService host;
  private final String token;

  HostTransport(Repository local, URIish uri, CodeHostService host, String token) {
    super(local, uri);
    this.host = host;
    this.token = token;
  }

  @Override
  public FetchConnection openFetch() throws NotSupportedException {
    throw new NotSupportedException("this transport only pushes");
  }

  @Override
  public PushConnection openPush() throws TransportException {
    return new Connection(this, host.openPipe(token));
  }

  @Override
  public void close() {
    // Each connection closes its own pipes.
  }

  /** One push connection over a pipe pair. */
  private static final class Connection extends BasePackPushConnection {
    private final CodeHostService.Pipe pipe;

    Connection(PackTransport transport, CodeHostService.Pipe pipe) throws TransportException {
      super(transport);
      this.pipe = pipe;
      init(pipe.fromHost(), pipe.toHost());
      readAdvertisedRefs();
    }

    @Override
    public void close() {
      super.close();
      try {
        pipe.worker().join(TimeUnit.SECONDS.toMillis(10));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
