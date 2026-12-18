# Patterns shared by the pre-commit and commit-msg hooks (sourced, not run).

# Who may author and commit: GitHub's private noreply addresses (and GitHub itself, for web edits).
ALLOWED_IDENTITY='@users\.noreply\.github\.com$|^noreply@github\.com$'

# Email addresses at personal mail providers.
PERSONAL_EMAIL='[A-Za-z0-9._%+-]+@(gmail|googlemail|outlook|hotmail|live|msn|passport|yahoo|ymail|rocketmail|aol|aim|icloud|me|mac|proton|protonmail|pm|tutanota|tuta|tutamail|gmx|web|mail|email|yandex|ya|zoho|zohomail|hey|fastmail|fastmail\.fm|hushmail|mailbox|posteo|runbox|disroot|riseup|qq|foxmail|163|126|yeah|sina|naver|daum|hanmail|rediffmail|libero|orange|free|laposte|t-online|seznam|wp|o2|interia|onet|inbox|rambler|mail\.ru|bk|list|comcast|verizon|att|sbcglobal|bellsouth|cox|charter|earthlink|optonline|btinternet|sky|virginmedia|shaw|rogers|sympatico|bigpond|optusnet|telstra|xtra)\.[A-Za-z.]{2,}'

# Private keys and common token formats (GitHub, AWS, Google, Slack, OpenAI, Anthropic, GitLab,
# JWTs such as Steam's refresh tokens), and password or key assignments with a value.
SECRET_TEXT='-----BEGIN ([A-Z]+ )*PRIVATE KEY-----|(^|[^A-Za-z0-9_])(gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[baprs]-[A-Za-z0-9-]{10,}|sk-(ant-|proj-)?[A-Za-z0-9_-]{32,}|glpat-[A-Za-z0-9_-]{20})|eyJ[A-Za-z0-9_-]{15,}\.eyJ[A-Za-z0-9_-]{10,}|(storePassword|keyPassword)[[:space:]]*[=:(][[:space:]]*["'"'"']?[A-Za-z0-9]|ks-pass[ =]+pass:[^ ]'

# File names that hold keys or credentials.
SECRET_FILES='\.(jks|keystore|p12|pfx|pem|pk8|key|ppk|dpapi)$|(^|/)lineage[^/]*\.bin$|(^|/)\.env(\.|$)|(^|/)\.git-credentials$|(^|/)id_(rsa|ecdsa|ed25519)$|(^|/)settings\.local\.json$'
