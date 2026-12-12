SHELL := /bin/sh

MC_PILOT_COMPOSE := docker compose -f compose.mc-pilot.yml
PROJECT_VERSION := $(shell sed -n 's/^projectVersion=//p' gradle.properties)

.PHONY: help test check smoke smoke-sponge paper mc-pilot-plugin mc-pilot-up mc-pilot-shell mc-pilot-down

help:
	@echo "Plugin Portal commands:"
	@echo "  make test   Run the fast MockBukkit test suite"
	@echo "  make check  Run tests and build the plugin"
	@echo "  make smoke  Test a real disposable Paper server and plugin install"
	@echo "  make smoke-sponge  Boot the newest SpongeVanilla and SpongeNeo with the Sponge JAR (needs make seed)"
	@echo "  make paper  Start a reusable Paper server against the local API"
	@echo "  make mc-pilot-up     Start the isolated MC Pilot test environment"
	@echo "  make mc-pilot-shell  Open a shell in the MC Pilot container"
	@echo "  make mc-pilot-down   Stop the MC Pilot container"

test:
	./gradlew test

check:
	./gradlew clean test build

smoke:
	./gradlew test
	./gradlew :plugin:paperSmoke

smoke-sponge:
	./gradlew :distribution-sponge:shadowJar
	bun scripts/smoke-run-sponge.ts

paper:
	./gradlew :plugin:runServer -PpluginPortalDev=true

mc-pilot-plugin:
	./gradlew :distribution:shadowJar -PpluginPortalOutputDir=$(CURDIR)/build/mc-pilot
	cp build/mc-pilot/PluginPortal-$(PROJECT_VERSION).jar build/mc-pilot/PluginPortal.jar
	chmod 644 build/mc-pilot/PluginPortal.jar
	chmod 1777 build/mc-pilot

mc-pilot-up: mc-pilot-plugin
	$(MC_PILOT_COMPOSE) up -d --build
	$(MC_PILOT_COMPOSE) exec -T mc-pilot mc-pilot-bootstrap
	$(MC_PILOT_COMPOSE) exec -T mc-pilot sh -c 'mct down >/dev/null 2>&1 || true; mct up --eula'

mc-pilot-shell:
	$(MC_PILOT_COMPOSE) exec mc-pilot sh

mc-pilot-down:
	-$(MC_PILOT_COMPOSE) exec -T mc-pilot mct down
	$(MC_PILOT_COMPOSE) down
