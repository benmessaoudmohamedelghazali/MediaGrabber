# Planner Golden Fixtures

Shared JSON test cases for verifying Rust/Kotlin planner parity.

Each `.json` file contains:
- `input`: the PlanIn request
- `expected`: the expected selector and key argument patterns

Both `cargo test` and `./gradlew :app:testDebugUnitTest` validate against these fixtures.
