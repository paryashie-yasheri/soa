ports {
  http = 61818
  server = 61819
  serf_lan = 61820
  serf_wan = 61821
  dns = 61822
  grpc = -1
  grpc_tls = -1
}

dns_config {
  only_passing = true
}

# Both accounts share loopback. Each agent checks the same processes directly.
services {
  id = "soa-organizations"
  name = "soa-organizations"
  address = "127.0.0.1"
  port = 61813
  check {
    http = "https://127.0.0.1:61813/health"
    tls_skip_verify = true
    interval = "5s"
    timeout = "2s"
  }
}

services {
  id = "soa-orgdirectory-1"
  name = "soa-orgdirectory"
  tags = ["soa-orgdirectory-1"]
  address = "127.0.0.1"
  port = 61816
  check {
    http = "http://127.0.0.1:61816/health"
    interval = "5s"
    timeout = "2s"
  }
}

services {
  id = "soa-orgdirectory-2"
  name = "soa-orgdirectory"
  tags = ["soa-orgdirectory-2"]
  address = "127.0.0.1"
  port = 61817
  check {
    http = "http://127.0.0.1:61817/health"
    interval = "5s"
    timeout = "2s"
  }
}

services {
  id = "soa-minio"
  name = "soa-minio"
  address = "127.0.0.1"
  port = 61823
  check {
    http = "http://127.0.0.1:61823/minio/health/live"
    interval = "5s"
    timeout = "2s"
  }
}
