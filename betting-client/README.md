# Betting Client

A Spring Shell client for the three services. It knows only their root URIs and discovers everything
else by following hypermedia links and templates.

- `command`: the shell commands, grouped into customer, wallet, wagering and admin commands.
- `hypermedia`: a small HAL client (links, templates, problem responses) with one client per service.

Start it with `scripts/run-client.sh`. See the root [README](../README.md#running-the-demo) for the
commands.
