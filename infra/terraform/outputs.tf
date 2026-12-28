output "cluster_name" {
  value = google_container_cluster.wakeel.name
}

output "image_repository" {
  value = "${var.region}-docker.pkg.dev/${var.project_id}/${google_artifact_registry_repository.images.repository_id}"
}

output "database_url" {
  description = "JDBC URL for DATABASE_URL. The password is in the state; put it in the wakeel-secrets Secret."
  value       = "jdbc:postgresql://${google_sql_database_instance.wakeel.private_ip_address}:5432/${google_sql_database.wakeel.name}"
}

output "database_password" {
  value     = random_password.db.result
  sensitive = true
}
