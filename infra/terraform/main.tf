# A cloud home for Wakeel: a GKE Autopilot cluster for the two roles, Cloud SQL for Postgres, and a
# registry for the image. The kind deployment in CI uses the same manifests in deploy/k8s, with the
# in-cluster Postgres swapped for this database.

resource "google_project_service" "apis" {
  for_each           = toset(["container.googleapis.com", "sqladmin.googleapis.com", "artifactregistry.googleapis.com", "servicenetworking.googleapis.com"])
  service            = each.value
  disable_on_destroy = false
}

resource "google_artifact_registry_repository" "images" {
  location      = var.region
  repository_id = "wakeel"
  format        = "DOCKER"
  depends_on    = [google_project_service.apis]
}

resource "google_compute_network" "vpc" {
  name                    = "wakeel"
  auto_create_subnetworks = true
  depends_on              = [google_project_service.apis]
}

# Private services access, so the database has no public IP.
resource "google_compute_global_address" "sql_range" {
  name          = "wakeel-sql"
  purpose       = "VPC_PEERING"
  address_type  = "INTERNAL"
  prefix_length = 16
  network       = google_compute_network.vpc.id
}

resource "google_service_networking_connection" "sql" {
  network                 = google_compute_network.vpc.id
  service                 = "servicenetworking.googleapis.com"
  reserved_peering_ranges = [google_compute_global_address.sql_range.name]
}

resource "google_container_cluster" "wakeel" {
  name                = "wakeel"
  location            = var.region
  enable_autopilot    = true
  network             = google_compute_network.vpc.id
  deletion_protection = true
  depends_on          = [google_project_service.apis]
}

resource "google_sql_database_instance" "wakeel" {
  name                = "wakeel"
  region              = var.region
  database_version    = "POSTGRES_17"
  deletion_protection = true

  settings {
    tier              = var.db_tier
    availability_type = "ZONAL"
    ip_configuration {
      ipv4_enabled    = false
      private_network = google_compute_network.vpc.id
    }
    backup_configuration {
      enabled                        = true
      point_in_time_recovery_enabled = true
    }
  }

  depends_on = [google_service_networking_connection.sql]
}

resource "google_sql_database" "wakeel" {
  name     = "wakeel"
  instance = google_sql_database_instance.wakeel.name
}

resource "random_password" "db" {
  length  = 32
  special = false
}

resource "google_sql_user" "wakeel" {
  name     = "wakeel"
  instance = google_sql_database_instance.wakeel.name
  password = random_password.db.result
}
