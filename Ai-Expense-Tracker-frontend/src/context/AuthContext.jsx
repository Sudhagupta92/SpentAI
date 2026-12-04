import { createContext, useContext, useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import { getUserProfile } from '../api/api';

const AuthContext = createContext(null);

export function AuthProvider({ children }) {
  const [user, setUser] = useState(null);
  const [token, setToken] = useState(null);
  const [isLoading, setIsLoading] = useState(true);
  const navigate = useNavigate();

  const isTokenExpired = (jwtToken) => {
    try {
      const parts = jwtToken.split('.');
      if (parts.length !== 3) return true;
      const base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
      const payload = JSON.parse(atob(base64));
      if (!payload.exp) return false;
      return payload.exp * 1000 < Date.now();
    } catch (e) {
      return true;
    }
  };

  useEffect(() => {
    const storedToken = localStorage.getItem('token');
    const storedUser = localStorage.getItem('user');
    
    if (storedToken && storedUser && !isTokenExpired(storedToken)) {
      setToken(storedToken);
      try {
        setUser(JSON.parse(storedUser));
      } catch (e) {
        localStorage.removeItem('user');
        localStorage.removeItem('token');
      }
    } else if (storedToken || storedUser) {
      localStorage.removeItem('user');
      localStorage.removeItem('token');
    }
    setIsLoading(false);
  }, []);

  const login = (authResponse) => {
  const userData = {
    id: authResponse.userId,           // ← userId
    name: authResponse.fullName,       // ← fullName
    username: authResponse.username,   // ← username
    email: authResponse.email || '',
  };

  setToken(authResponse.token);
  setUser(userData);
  localStorage.setItem('token', authResponse.token);
  localStorage.setItem('user', JSON.stringify(userData));
};

  useEffect(() => {
    let cancelled = false;
    if (!token || !user?.id || user?.email) {
      return undefined;
    }

    getUserProfile(user.id)
      .then((profile) => {
        if (cancelled || !profile) return;
        const enriched = {
          ...user,
          name: profile.fullName || user.name,
          username: profile.username || user.username,
          email: profile.email || '',
        };
        setUser(enriched);
        localStorage.setItem('user', JSON.stringify(enriched));
      })
      .catch(() => {
        // Non-blocking enrichment; Settings page can surface profile errors explicitly
      });

    return () => {
      cancelled = true;
    };
  }, [token, user?.id, user?.email]);

  const logout = () => {
    setUser(null);
    setToken(null);
    localStorage.removeItem('token');
    localStorage.removeItem('user');
    navigate('/login');
  };

  const updateUserData = (newUserData) => {
    setUser(newUserData);
    localStorage.setItem('user', JSON.stringify(newUserData));
  };

  const value = {
    user,
    token,
    isAuthenticated: !!token,
    isLoading,
    login,
    logout,
    updateUserData,
  };

  return (
    <AuthContext.Provider value={value}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
}
