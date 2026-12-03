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
