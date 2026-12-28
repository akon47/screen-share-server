# Screen Share Server

<p>

  <img src="https://counter.kimhwan.com/?key=github-akon47-screen-share-server" />
  <img alt="GitHub" src="https://img.shields.io/github/license/akon47/screen-share-server">
  <img alt="GitHub stars" src="https://img.shields.io/github/stars/akon47/screen-share-server">
</p>

The signaling & backend server for the [Screen Share](https://github.com/akon47/screen-share) service, built with the Spring Framework. It connects WebRTC peers and relays all in-room messaging — the actual media stream stays peer-to-peer and never passes through this server.

## ✨ Features
- **WebRTC signaling** over WebSocket (SockJS) — relays SDP offers/answers and ICE candidates between host and viewers.
- **Channel management** — create rooms (public or private, with an optional password) and join them. After ten wrong passwords an address has to wait five minutes.
- **Public channel listing** — exposes currently active public rooms with their live viewer counts.
- **JWT-based access** — hosts and guests receive a token for one channel (host / guest role) when creating or joining it. Reading and writing messages needs a token of that channel.
- **Reconnecting** — a reloaded page or a phone that switches networks gets its seat back; others are told whether somebody left on purpose or lost the connection.
- **Real-time messaging relay** — text chat, nickname updates, join/leave events, emoji reactions and host drawing annotations (draw / clear).
- **Removing viewers** — whoever the host removes can no longer use their token.
- **Chat history** with cursor-based paging.
- **Short-lived STUN/TURN credentials** issued per session for connections on restrictive networks.
- **Automatic channel cleanup** — empty rooms are deleted together with their messages.
- **Request log without secrets** — passwords, tokens and messages are masked.
- **Redis** for channel/session state and **Swagger** API documentation.

## 🛠️ Tech Stack
- Java 17 + Spring Boot 2.7 (Spring Security, Spring WebSocket, Spring Data JPA)
- Redis, JWT, Swagger (springfox)

## 📄 API Document

[https://api.screenshare.kimhwan.com/swagger-ui/index.html](https://api.screenshare.kimhwan.com/swagger-ui/index.html)

## 💻 Development
JDK 17 is needed. The default profile `local` keeps its data in an H2 file in the home directory (recreated on every start) and starts a Redis of its own on port 6379:

```bash
# run on http://localhost:8080
./gradlew bootRun

# run the tests
./gradlew test

# build build/libs/*.jar
./gradlew bootJar
```

The front end is expected on `http://localhost:8081` (`allowedOrigins`).

## ⚙️ Configuration
The profile `prod` uses MySQL and an external Redis. The image does not contain the values below. Put them into an `application-prod.yml` on the server and mount its folder with `-v <folder>:/config:ro`, or give them as environment variables. Never commit them or build them into the image:

| Property | Meaning |
| --- | --- |
| `spring.datasource.url`, `.username`, `.password` | MySQL database |
| `spring.redis.host`, `spring.redis.port` | Redis |
| `jwt.base64-secret` | Key that signs the tokens, at least 32 random bytes in Base64 |
| `allowedOrigins` | Address of the front end (the image has `https://screenshare.kimhwan.com`) |
| `cloudflare.turn.key-id`, `cloudflare.turn.api-token` | Cloudflare TURN key; without it only STUN is used |
| `cloudflare.turn.account-id`, `cloudflare.turn.analytics-token`, `cloudflare.turn.monthly-budget-gb` | Stops handing out TURN access when the monthly traffic reaches the budget |

Behind a reverse proxy, pass on `X-Forwarded-For` and `X-Forwarded-Proto` and allow WebSocket upgrades for `/ws`.

## 🚀 Service
https://screenshare.kimhwan.com/

## 🎆 Contributing
- This project is an open source project. Anyone can contribute in any way.

## 🐞 Bug Report
- If you find a bug, please report to us posting [issues](https://github.com/akon47/screen-share/issues) on GitHub.
