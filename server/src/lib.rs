//! Gün Defteri eşitleme sunucusu.
//! GET  /sync  -> {"rev": n, "data": ...}
//! PUT  /sync  {"rev": n, "data": ...} -> 200 yeni sürüm, 409 güncel kayıt

pub mod logic;

use logic::{authorized, push, Doc, PushError};
use worker::*;

const CORS: [(&str, &str); 4] = [
    ("Access-Control-Allow-Origin", "*"),
    ("Access-Control-Allow-Methods", "GET, PUT, OPTIONS"),
    ("Access-Control-Allow-Headers", "Authorization, Content-Type"),
    ("Cache-Control", "no-store"),
];

fn with_cors(response: Response) -> Result<Response> {
    let headers = Headers::new();
    for (name, value) in response.headers().entries() {
        headers.set(&name, &value)?;
    }
    for (name, value) in CORS {
        headers.set(name, value)?;
    }
    Ok(response.with_headers(headers))
}

#[event(fetch)]
async fn fetch(req: Request, env: Env, _ctx: Context) -> Result<Response> {
    if req.method() == Method::Options {
        return with_cors(Response::empty()?.with_status(204));
    }
    if req.path() != "/sync" {
        return with_cors(Response::error("Bulunamadı", 404)?);
    }
    let secret = env.secret("SYNC_KEY").map(|s| s.to_string()).unwrap_or_default();
    let header = req.headers().get("Authorization")?;
    if !authorized(header.as_deref(), &secret) {
        return with_cors(Response::error("Şifre yanlış", 401)?);
    }
    let stub = env.durable_object("NOTEBOOK")?.id_from_name("defter")?.get_stub()?;
    with_cors(stub.fetch_with_request(req).await?)
}

/// Tek defter, tek nesne: yazmalar sırayla işlenir.
#[durable_object]
pub struct Notebook {
    state: State,
}

impl DurableObject for Notebook {
    fn new(state: State, _env: Env) -> Self {
        Self { state }
    }

    async fn fetch(&self, mut req: Request) -> Result<Response> {
        // Gövde, kayıt okunmadan önce alınır; okuma ile yazma arasında başka istek giremez.
        let incoming = match req.method() {
            Method::Get => None,
            Method::Put => match req.json::<Doc>().await {
                Ok(doc) => Some(doc),
                Err(_) => return Response::error("Geçersiz veri", 400),
            },
            _ => return Response::error("Desteklenmeyen istek", 405),
        };
        let storage = self.state.storage();
        let current: Doc = match storage.get::<String>("doc").await? {
            Some(text) => serde_json::from_str(&text)?,
            None => Doc::default(),
        };
        let Some(incoming) = incoming else {
            return Response::from_json(&current);
        };
        match push(&current, incoming) {
            Ok(next) => {
                storage.put("doc", serde_json::to_string(&next)?).await?;
                Response::from_json(&next)
            }
            Err(PushError::Conflict) => Ok(Response::from_json(&current)?.with_status(409)),
            Err(PushError::Invalid) => Response::error("Geçersiz veri", 400),
        }
    }
}
